package cc.ryanc.tinyimage.provider.tinypng;

import cc.ryanc.tinyimage.provider.CompressionErrorCodes;
import cc.ryanc.tinyimage.provider.CompressionException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.netty.channel.ChannelOption;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.netty.http.client.HttpClient;

@Slf4j
@Component
public class TinyPngClient {

    public static final URI DEFAULT_BASE_URI = URI.create("https://api.tinify.com");

    private static final String BASE_URI_PROPERTY = "tinyimage.tinypng.base-url";

    private static final int MAX_JSON_RESPONSE_BYTES = 1024 * 1024;

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

    private static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(120);

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final URI baseUri;

    private final URI shrinkUri;

    private final WebClient webClient;

    @Autowired
    public TinyPngClient(Environment environment) {
        this(resolveBaseUri(environment));
    }

    TinyPngClient(URI baseUri) {
        this.baseUri = validateBaseUri(baseUri);
        this.shrinkUri = this.baseUri.resolve("/shrink");
        var httpClient = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, (int) CONNECT_TIMEOUT.toMillis())
                .responseTimeout(RESPONSE_TIMEOUT)
                .followRedirect(false);
        var strategies = ExchangeStrategies.builder()
                .codecs(configurer -> configurer.defaultCodecs().maxInMemorySize(MAX_JSON_RESPONSE_BYTES))
                .build();
        this.webClient = WebClient.builder()
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .exchangeStrategies(strategies)
                .build();
    }

    public Mono<UploadResponse> upload(Path sourceFile, String mediaType, String apiKey) {
        return Mono.defer(() -> {
                    MediaType contentType;
                    try {
                        contentType = MediaType.parseMediaType(mediaType);
                    } catch (IllegalArgumentException error) {
                        return Mono.error(new CompressionException(
                                CompressionErrorCodes.UNSUPPORTED_MEDIA_TYPE,
                                CompressionException.ErrorScope.ATTACHMENT,
                                "不支持的图片格式"));
                    }
                    return webClient
                            .post()
                            .uri(shrinkUri)
                            .headers(headers -> {
                                headers.setContentType(contentType);
                                headers.setBasicAuth("api", apiKey, StandardCharsets.UTF_8);
                            })
                            .body(BodyInserters.fromResource(new FileSystemResource(sourceFile)))
                            .exchangeToMono(response -> handleUploadResponse(response, apiKey));
                })
                .onErrorMap(
                        error -> error instanceof WebClientRequestException,
                        error -> new CompressionException(
                                CompressionErrorCodes.NETWORK_ERROR,
                                CompressionException.ErrorScope.JOB,
                                "无法连接 TinyPNG",
                                error));
    }

    public Mono<Path> download(URI location, String apiKey, long expectedSize) {
        return Mono.defer(() -> {
                    URI target;
                    try {
                        target = resolveTrustedLocation(location);
                    } catch (CompressionException error) {
                        return Mono.error(error);
                    }
                    return webClient
                            .get()
                            .uri(target)
                            .headers(headers -> headers.setBasicAuth("api", apiKey, StandardCharsets.UTF_8))
                            .exchangeToMono(response -> {
                                if (!response.statusCode().is2xxSuccessful()) {
                                    return response.bodyToMono(String.class)
                                            .defaultIfEmpty("")
                                            .flatMap(body -> Mono.error(mapHttpError(response.statusCode(), body)));
                                }
                                return writeResponseToTempFile(response.bodyToFlux(DataBuffer.class), expectedSize);
                            });
                })
                .onErrorMap(
                        error -> error instanceof WebClientRequestException,
                        error -> new CompressionException(
                                CompressionErrorCodes.NETWORK_ERROR,
                                CompressionException.ErrorScope.JOB,
                                "无法从 TinyPNG 下载压缩结果",
                                error));
    }

    private Mono<UploadResponse> handleUploadResponse(
            org.springframework.web.reactive.function.client.ClientResponse response, String apiKey) {
        if (!response.statusCode().is2xxSuccessful()) {
            return response.bodyToMono(String.class)
                    .defaultIfEmpty("")
                    .flatMap(body -> Mono.error(mapHttpError(response.statusCode(), body)));
        }
        var locationHeader = response.headers().asHttpHeaders().getFirst(HttpHeaders.LOCATION);
        return response.bodyToMono(String.class)
                .defaultIfEmpty("")
                .map(body -> parseUploadResponse(
                        body, locationHeader, response.headers().asHttpHeaders()));
    }

    private UploadResponse parseUploadResponse(String body, String locationHeader, HttpHeaders headers) {
        try {
            JsonNode root = OBJECT_MAPPER.readTree(body);
            var input = root.path("input");
            var output = root.path("output");
            var inputSize = requiredLong(input, "size");
            var outputSize = requiredLong(output, "size");
            var outputType = requiredText(output, "type");
            var outputWidth = requiredInt(output, "width");
            var outputHeight = requiredInt(output, "height");
            var inputType = optionalText(input, "type");
            var location = parseLocation(locationHeader);
            var usageCount = parseUsageCount(headers.getFirst("Compression-Count"));
            return new UploadResponse(
                    inputSize, inputType, outputSize, outputType, outputWidth, outputHeight, location, usageCount);
        } catch (CompressionException error) {
            throw error;
        } catch (Exception error) {
            log.warn(
                    "Failed to parse TinyPNG upload response: {}",
                    error.getClass().getSimpleName());
            throw new CompressionException(
                    CompressionErrorCodes.UPSTREAM_UNAVAILABLE,
                    CompressionException.ErrorScope.JOB,
                    "TinyPNG 返回了无法解析的响应",
                    error);
        }
    }

    private Mono<Path> writeResponseToTempFile(org.reactivestreams.Publisher<DataBuffer> body, long expectedSize) {
        return Mono.fromCallable(() -> Files.createTempFile("tinyimage-", ".tmp"))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(tempFile -> DataBufferUtils.write(
                                body,
                                tempFile,
                                StandardOpenOption.CREATE,
                                StandardOpenOption.TRUNCATE_EXISTING,
                                StandardOpenOption.WRITE)
                        .then(Mono.fromCallable(() -> verifyDownloadedFile(tempFile, expectedSize))
                                .subscribeOn(Schedulers.boundedElastic()))
                        .onErrorResume(error -> Mono.fromRunnable(() -> deleteQuietly(tempFile))
                                .subscribeOn(Schedulers.boundedElastic())
                                .then(Mono.error(mapFileError(error))))
                        .doOnCancel(() -> deleteQuietly(tempFile)));
    }

    private Path verifyDownloadedFile(Path tempFile, long expectedSize) throws IOException {
        long actualSize = Files.size(tempFile);
        if (expectedSize > 0 && actualSize != expectedSize) {
            deleteQuietly(tempFile);
            throw new CompressionException(
                    CompressionErrorCodes.UPSTREAM_UNAVAILABLE,
                    CompressionException.ErrorScope.JOB,
                    "TinyPNG 下载的压缩结果大小不一致");
        }
        return tempFile;
    }

    private CompressionException mapFileError(Throwable error) {
        if (error instanceof CompressionException compressionException) {
            return compressionException;
        }
        return new CompressionException(
                CompressionErrorCodes.FILE_IO, CompressionException.ErrorScope.ATTACHMENT, "无法保存压缩结果", error);
    }

    private CompressionException mapHttpError(HttpStatusCode status, String body) {
        var upstreamMessage = readUpstreamErrorMessage(body);
        var lower = upstreamMessage.toLowerCase(Locale.ROOT);
        if (status.value() == 401) {
            return new CompressionException(
                    CompressionErrorCodes.INVALID_API_KEY, CompressionException.ErrorScope.JOB, "TinyPNG API Key 无效");
        }
        if (status.value() == 429) {
            if (lower.contains("monthly") || lower.contains("limit") || lower.contains("quota")) {
                return new CompressionException(
                        CompressionErrorCodes.QUOTA_EXHAUSTED,
                        CompressionException.ErrorScope.JOB,
                        "TinyPNG 本月压缩额度已用完");
            }
            return new CompressionException(
                    CompressionErrorCodes.RATE_LIMITED, CompressionException.ErrorScope.JOB, "TinyPNG 请求过于频繁，请稍后重试");
        }
        if (status.value() == 400) {
            return new CompressionException(
                    CompressionErrorCodes.INVALID_IMAGE, CompressionException.ErrorScope.ATTACHMENT, "TinyPNG 无法处理该图片");
        }
        if (status.value() == 404) {
            return new CompressionException(
                    CompressionErrorCodes.RESULT_EXPIRED,
                    CompressionException.ErrorScope.ATTACHMENT,
                    "TinyPNG 压缩结果已过期");
        }
        if (status.value() == 415) {
            return new CompressionException(
                    CompressionErrorCodes.UNSUPPORTED_MEDIA_TYPE,
                    CompressionException.ErrorScope.ATTACHMENT,
                    "TinyPNG 不支持该图片格式");
        }
        return new CompressionException(
                CompressionErrorCodes.UPSTREAM_UNAVAILABLE, CompressionException.ErrorScope.JOB, "TinyPNG 服务暂时不可用");
    }

    private static String readUpstreamErrorMessage(String body) {
        if (!StringUtils.hasText(body)) {
            return "";
        }
        try {
            JsonNode root = OBJECT_MAPPER.readTree(body);
            return root.path("message").asText("");
        } catch (Exception ignored) {
            return "";
        }
    }

    private URI parseLocation(String locationHeader) {
        if (!StringUtils.hasText(locationHeader)) {
            throw new CompressionException(
                    CompressionErrorCodes.UPSTREAM_UNAVAILABLE,
                    CompressionException.ErrorScope.JOB,
                    "TinyPNG 响应缺少压缩结果地址");
        }
        try {
            return resolveTrustedLocation(URI.create(locationHeader.trim()));
        } catch (IllegalArgumentException error) {
            throw new CompressionException(
                    CompressionErrorCodes.UPSTREAM_UNAVAILABLE,
                    CompressionException.ErrorScope.JOB,
                    "TinyPNG 返回了无效的压缩结果地址",
                    error);
        }
    }

    private URI resolveTrustedLocation(URI location) {
        var resolved = location.isAbsolute() ? location : baseUri.resolve(location);
        if (!sameOrigin(baseUri, resolved)) {
            throw new CompressionException(
                    CompressionErrorCodes.UPSTREAM_UNAVAILABLE,
                    CompressionException.ErrorScope.JOB,
                    "TinyPNG 返回了不受信任的压缩结果地址");
        }
        return resolved;
    }

    private static boolean sameOrigin(URI first, URI second) {
        if (second.getHost() == null || second.getUserInfo() != null) {
            return false;
        }
        return first.getScheme().equalsIgnoreCase(second.getScheme())
                && first.getHost().equalsIgnoreCase(second.getHost())
                && effectivePort(first) == effectivePort(second);
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() >= 0) {
            return uri.getPort();
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private static Integer parseUsageCount(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            int count = Integer.parseInt(value.trim());
            return count >= 0 ? count : null;
        } catch (NumberFormatException error) {
            return null;
        }
    }

    private static long requiredLong(JsonNode node, String field) {
        var value = node.get(field);
        if (value == null || !value.isNumber()) {
            throw new CompressionException(
                    CompressionErrorCodes.UPSTREAM_UNAVAILABLE,
                    CompressionException.ErrorScope.JOB,
                    "TinyPNG 响应缺少必要字段");
        }
        return value.asLong();
    }

    private static int requiredInt(JsonNode node, String field) {
        var value = node.get(field);
        if (value == null || !value.isInt()) {
            throw new CompressionException(
                    CompressionErrorCodes.UPSTREAM_UNAVAILABLE,
                    CompressionException.ErrorScope.JOB,
                    "TinyPNG 响应缺少必要字段");
        }
        return value.asInt();
    }

    private static String requiredText(JsonNode node, String field) {
        var value = optionalText(node, field);
        if (!StringUtils.hasText(value)) {
            throw new CompressionException(
                    CompressionErrorCodes.UPSTREAM_UNAVAILABLE,
                    CompressionException.ErrorScope.JOB,
                    "TinyPNG 响应缺少必要字段");
        }
        return value;
    }

    private static String optionalText(JsonNode node, String field) {
        var value = node.get(field);
        if (value == null || !value.isTextual()) {
            return null;
        }
        var text = value.asText().trim();
        return text.isEmpty() ? null : text;
    }

    private static URI resolveBaseUri(Environment environment) {
        var override = Optional.ofNullable(environment.getProperty(BASE_URI_PROPERTY))
                .filter(StringUtils::hasText)
                .orElseGet(() -> System.getProperty(BASE_URI_PROPERTY));
        if (!StringUtils.hasText(override)) {
            return DEFAULT_BASE_URI;
        }
        try {
            var candidate = validateBaseUri(URI.create(override.trim()));
            if (!isPrivateDestination(candidate.getHost())) {
                log.warn("Ignoring TinyPNG base URL override because it does not target a private or loopback address");
                return DEFAULT_BASE_URI;
            }
            log.info("Using TinyPNG development base URL override: {}", candidate);
            return candidate;
        } catch (Exception error) {
            log.warn("Ignoring invalid TinyPNG base URL override");
            return DEFAULT_BASE_URI;
        }
    }

    private static URI validateBaseUri(URI uri) {
        if (uri == null
                || uri.getScheme() == null
                || uri.getHost() == null
                || uri.getUserInfo() != null
                || uri.getQuery() != null
                || uri.getFragment() != null
                || (StringUtils.hasText(uri.getPath()) && !"/".equals(uri.getPath()))) {
            throw new IllegalArgumentException("Invalid TinyPNG base URL");
        }
        var scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"https".equals(scheme) && !"http".equals(scheme)) {
            throw new IllegalArgumentException("Unsupported TinyPNG base URL scheme");
        }
        return URI.create(scheme + "://" + formatHost(uri.getHost()) + (uri.getPort() >= 0 ? ":" + uri.getPort() : ""));
    }

    private static String formatHost(String host) {
        return host.contains(":") && !host.startsWith("[") ? "[" + host + "]" : host;
    }

    private static boolean isPrivateDestination(String host) {
        try {
            InetAddress[] addresses = InetAddress.getAllByName(host);
            if (addresses.length == 0) {
                return false;
            }
            for (InetAddress address : addresses) {
                boolean allowed =
                        address.isLoopbackAddress() || address.isSiteLocalAddress() || address.isLinkLocalAddress();
                if (!allowed) {
                    return false;
                }
            }
            return true;
        } catch (Exception error) {
            return false;
        }
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // Best-effort cleanup of temporary files.
        }
    }

    public record UploadResponse(
            long inputSize,
            String inputType,
            long outputSize,
            String outputType,
            int outputWidth,
            int outputHeight,
            URI location,
            Integer usageCount) {}
}
