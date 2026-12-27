package cc.ryanc.tinyimage.provider.tinypng;

import cc.ryanc.tinyimage.provider.CompressionErrorCodes;
import cc.ryanc.tinyimage.provider.CompressionException;
import io.netty.channel.ChannelOption;
import io.netty.handler.timeout.ReadTimeoutHandler;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.DisposableBean;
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
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.netty.http.client.HttpClient;
import reactor.netty.http.client.PrematureCloseException;
import reactor.netty.resources.ConnectionProvider;
import reactor.util.retry.Retry;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Slf4j
@Component
public class TinyPngClient implements DisposableBean {

    public static final URI DEFAULT_BASE_URI = URI.create("https://api.tinify.com");

    private static final String BASE_URI_PROPERTY = "tinyimage.tinypng.base-url";

    private static final int MAX_JSON_RESPONSE_BYTES = 1024 * 1024;

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(20);

    private static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(180);

    private static final Duration READ_TIMEOUT = Duration.ofSeconds(120);

    private static final Duration POOL_MAX_IDLE_TIME = Duration.ofSeconds(20);

    private static final Duration POOL_MAX_LIFE_TIME = Duration.ofSeconds(90);

    private static final Duration POOL_EVICT_INTERVAL = Duration.ofSeconds(30);

    private static final int UPLOAD_MAX_RETRIES = 1;

    private static final int DOWNLOAD_MAX_RETRIES = 3;

    private static final Duration DEFAULT_RETRY_BACKOFF = Duration.ofSeconds(1);

    private static final Duration TEST_RETRY_BACKOFF = Duration.ofMillis(10);

    private static final JsonMapper JSON_MAPPER = JsonMapper.shared();

    private final URI baseUri;

    private final URI shrinkUri;

    private final ConnectionProvider connectionProvider;

    private final WebClient webClient;

    private final Duration retryBackoff;

    @Autowired
    public TinyPngClient(Environment environment) {
        this(resolveBaseUri(environment), DEFAULT_RETRY_BACKOFF);
    }

    TinyPngClient(URI baseUri) {
        this(baseUri, TEST_RETRY_BACKOFF);
    }

    TinyPngClient(URI baseUri, Duration retryBackoff) {
        this.baseUri = validateBaseUri(baseUri);
        this.shrinkUri = this.baseUri.resolve("/shrink");
        this.retryBackoff = retryBackoff == null ? DEFAULT_RETRY_BACKOFF : retryBackoff;
        this.connectionProvider = ConnectionProvider.builder("tinyimage-tinypng")
                .maxConnections(16)
                .maxIdleTime(POOL_MAX_IDLE_TIME)
                .maxLifeTime(POOL_MAX_LIFE_TIME)
                .evictInBackground(POOL_EVICT_INTERVAL)
                .build();
        var httpClient = HttpClient.create(this.connectionProvider)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, (int) CONNECT_TIMEOUT.toMillis())
                .option(ChannelOption.SO_KEEPALIVE, true)
                .responseTimeout(RESPONSE_TIMEOUT)
                .doOnConnected(conn -> conn.addHandlerLast(
                        "tinyimageReadTimeout", new ReadTimeoutHandler(READ_TIMEOUT.toSeconds(), TimeUnit.SECONDS)))
                .followRedirect(false);
        var strategies = ExchangeStrategies.builder()
                .codecs(configurer -> configurer.defaultCodecs().maxInMemorySize(MAX_JSON_RESPONSE_BYTES))
                .build();
        this.webClient = WebClient.builder()
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .exchangeStrategies(strategies)
                .build();
    }

    @Override
    public void destroy() {
        connectionProvider.disposeLater().subscribe();
    }

    /**
     * Validates an API key without consuming monthly compression quota by posting an empty body to {@code /shrink}
     * (matching Tinify official SDK behavior: 400/429/2xx indicate an authenticated key and carry
     * {@code Compression-Count}; 401 indicates an invalid key).
     */
    public Mono<ValidationResponse> validate(String apiKey) {
        return webClient
                .post()
                .uri(shrinkUri)
                .headers(headers -> headers.setBasicAuth("api", apiKey, StandardCharsets.UTF_8))
                .exchangeToMono(this::handleValidationResponse)
                .onErrorResume(
                        error -> !(error instanceof CompressionException) && isTransportFailure(error), error -> {
                            log.warn("TinyPNG connection test failed due to transport error: {}", error.getMessage());
                            return Mono.just(new ValidationResponse(
                                    false, CompressionErrorCodes.NETWORK_ERROR, "无法连接 TinyPNG", null));
                        })
                .onErrorResume(
                        CompressionException.class,
                        error -> Mono.just(new ValidationResponse(false, error.getCode(), error.getMessage(), null)));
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
                            .exchangeToMono(this::handleUploadResponse);
                })
                .retryWhen(preResponseRetrySpec("upload"))
                .onErrorMap(
                        error -> !(error instanceof CompressionException) && isTransportFailure(error),
                        error -> new CompressionException(
                                CompressionErrorCodes.NETWORK_ERROR,
                                CompressionException.ErrorScope.JOB,
                                "无法连接 TinyPNG",
                                error));
    }

    public static final long DEFAULT_MAX_DOWNLOAD_BYTES = 500L * 1024 * 1024;

    public Mono<Path> download(URI location, String apiKey, long expectedSize) {
        return download(location, apiKey, expectedSize, DEFAULT_MAX_DOWNLOAD_BYTES);
    }

    public Mono<Path> download(URI location, String apiKey, long expectedSize, long maxBytes) {
        long effectiveMaxBytes = resolveMaxBytes(expectedSize, maxBytes);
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
                                var contentLength = response.headers().contentLength();
                                if (contentLength.isPresent()) {
                                    long declared = contentLength.getAsLong();
                                    if (declared > effectiveMaxBytes) {
                                        return response.releaseBody().then(Mono.error(responseTooLargeException()));
                                    }
                                    if (expectedSize > 0 && declared != expectedSize) {
                                        return response.releaseBody()
                                                .then(Mono.error(new CompressionException(
                                                        CompressionErrorCodes.UPSTREAM_UNAVAILABLE,
                                                        CompressionException.ErrorScope.JOB,
                                                        "TinyPNG 响应声明的文件大小与预期不一致")));
                                    }
                                }
                                return writeResponseToTempFile(
                                        response.bodyToFlux(DataBuffer.class), expectedSize, effectiveMaxBytes);
                            });
                })
                .onErrorMap(
                        error -> !(error instanceof CompressionException) && isTransportFailure(error),
                        error -> new CompressionException(
                                CompressionErrorCodes.NETWORK_ERROR,
                                CompressionException.ErrorScope.JOB,
                                "无法从 TinyPNG 下载压缩结果",
                                error))
                .retryWhen(downloadRetrySpec("download"));
    }

    public Mono<TransformResponse> transformAndDownload(
            URI location, String apiKey, @Nullable ResizeSpec resize, List<String> preserve) {
        return transformAndDownload(location, apiKey, resize, preserve, DEFAULT_MAX_DOWNLOAD_BYTES);
    }

    public Mono<TransformResponse> transformAndDownload(
            URI location, String apiKey, @Nullable ResizeSpec resize, List<String> preserve, long maxBytes) {
        long effectiveMaxBytes = resolveMaxBytes(-1L, maxBytes);
        return Mono.defer(() -> {
                    URI target;
                    String payload;
                    try {
                        target = resolveTrustedLocation(location);
                        payload = buildTransformPayload(resize, preserve);
                    } catch (CompressionException error) {
                        return Mono.error(error);
                    }
                    return webClient
                            .post()
                            .uri(target)
                            .headers(headers -> {
                                headers.setContentType(MediaType.APPLICATION_JSON);
                                headers.setBasicAuth("api", apiKey, StandardCharsets.UTF_8);
                            })
                            .bodyValue(payload)
                            .exchangeToMono(response -> {
                                if (!response.statusCode().is2xxSuccessful()) {
                                    return response.bodyToMono(String.class)
                                            .defaultIfEmpty("")
                                            .flatMap(body -> Mono.error(mapHttpError(response.statusCode(), body)));
                                }
                                var contentLength = response.headers().contentLength();
                                if (contentLength.isPresent() && contentLength.getAsLong() > effectiveMaxBytes) {
                                    return response.releaseBody().then(Mono.error(responseTooLargeException()));
                                }
                                var headers = response.headers().asHttpHeaders();
                                var usageCount = parsePositiveInt(headers.getFirst("Compression-Count"));
                                var width = parsePositiveInt(headers.getFirst("Image-Width"));
                                var height = parsePositiveInt(headers.getFirst("Image-Height"));
                                var contentType = headers.getContentType();
                                var outputType = contentType == null
                                        ? null
                                        : contentType.getType() + "/" + contentType.getSubtype();
                                long declaredSize = contentLength.isPresent() && contentLength.getAsLong() > 0
                                        ? contentLength.getAsLong()
                                        : -1L;
                                return writeResponseToTempFile(
                                                response.bodyToFlux(DataBuffer.class), declaredSize, effectiveMaxBytes)
                                        .flatMap(file -> Mono.fromCallable(() -> {
                                                    long actualSize = Files.size(file);
                                                    return new TransformResponse(
                                                            file, actualSize, outputType, width, height, usageCount);
                                                })
                                                .subscribeOn(Schedulers.boundedElastic()));
                            });
                })
                .onErrorMap(
                        error -> !(error instanceof CompressionException) && isTransportFailure(error),
                        error -> new CompressionException(
                                CompressionErrorCodes.NETWORK_ERROR,
                                CompressionException.ErrorScope.JOB,
                                "无法从 TinyPNG 获取处理结果",
                                error))
                .retryWhen(
                        resize != null
                                ? preResponseRetrySpec("transformAndDownload(resize)")
                                : downloadRetrySpec("transformAndDownload"));
    }

    private Retry preResponseRetrySpec(String operation) {
        return Retry.backoff(UPLOAD_MAX_RETRIES, retryBackoff)
                .maxBackoff(retryBackoff.multipliedBy(2))
                .filter(TinyPngClient::isRetryableUploadFailure)
                .doBeforeRetry(signal -> log.warn(
                        "Retrying TinyPNG {} attempt {}/{} after pre-response connection failure: {}",
                        operation,
                        signal.totalRetries() + 1,
                        UPLOAD_MAX_RETRIES,
                        signal.failure().getMessage()))
                .onRetryExhaustedThrow((spec, signal) -> signal.failure());
    }

    private Retry downloadRetrySpec(String operation) {
        return Retry.backoff(DOWNLOAD_MAX_RETRIES, retryBackoff)
                .maxBackoff(retryBackoff.multipliedBy(8))
                .filter(TinyPngClient::isRetryableDownloadFailure)
                .doBeforeRetry(signal -> log.warn(
                        "Retrying TinyPNG {} attempt {}/{} after transient download failure: {}",
                        operation,
                        signal.totalRetries() + 1,
                        DOWNLOAD_MAX_RETRIES,
                        signal.failure().getMessage()))
                .onRetryExhaustedThrow((spec, signal) -> signal.failure());
    }

    private static boolean isRetryableUploadFailure(Throwable error) {
        Throwable current = error;
        int depth = 0;
        while (current != null && depth++ < 8) {
            if (current instanceof PrematureCloseException) {
                var message = current.getMessage();
                return message != null && message.contains("BEFORE response");
            }
            current = current.getCause();
        }
        return false;
    }

    private static boolean isRetryableDownloadFailure(Throwable error) {
        if (error instanceof CompressionException ce) {
            return CompressionErrorCodes.NETWORK_ERROR.equals(ce.getCode());
        }
        return isTransportFailure(error);
    }

    private Mono<ValidationResponse> handleValidationResponse(ClientResponse response) {
        var headers = response.headers().asHttpHeaders();
        var usageCount = parsePositiveInt(headers.getFirst("Compression-Count"));
        int statusCode = response.statusCode().value();
        return response.bodyToMono(String.class).defaultIfEmpty("").flatMap(body -> {
            if (statusCode == 400 || response.statusCode().is2xxSuccessful()) {
                return Mono.just(new ValidationResponse(true, "ok", "TinyPNG API Key 验证通过", usageCount));
            }
            if (statusCode == 401) {
                return Mono.just(new ValidationResponse(
                        false, CompressionErrorCodes.INVALID_API_KEY, "TinyPNG API Key 无效", null));
            }
            if (statusCode == 429) {
                var error = mapHttpError(response.statusCode(), body);
                return Mono.just(new ValidationResponse(false, error.getCode(), error.getMessage(), usageCount));
            }
            return Mono.error(mapHttpError(response.statusCode(), body));
        });
    }

    private Mono<UploadResponse> handleUploadResponse(ClientResponse response) {
        if (!response.statusCode().is2xxSuccessful()) {
            return response.bodyToMono(String.class)
                    .defaultIfEmpty("")
                    .flatMap(body -> Mono.error(mapHttpError(response.statusCode(), body)));
        }
        var headers = response.headers().asHttpHeaders();
        var locationHeader = headers.getFirst(HttpHeaders.LOCATION);
        return response.bodyToMono(String.class)
                .defaultIfEmpty("")
                .map(body -> parseUploadResponse(body, locationHeader, headers));
    }

    private UploadResponse parseUploadResponse(String body, String locationHeader, HttpHeaders headers) {
        try {
            JsonNode root = JSON_MAPPER.readTree(body);
            var input = root.path("input");
            var output = root.path("output");
            var inputSize = requiredLong(input, "size");
            var outputSize = requiredLong(output, "size");
            var outputType = requiredText(output, "type");
            var outputWidth = requiredInt(output, "width");
            var outputHeight = requiredInt(output, "height");
            var inputType = optionalText(input, "type");
            var location = parseLocation(locationHeader);
            var usageCount = parsePositiveInt(headers.getFirst("Compression-Count"));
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

    private static String buildTransformPayload(@Nullable ResizeSpec resize, List<String> preserve) {
        var root = new LinkedHashMap<String, Object>();
        if (resize != null) {
            var resizeMap = new LinkedHashMap<String, Object>();
            resizeMap.put("method", resize.method());
            if (resize.width() != null) {
                resizeMap.put("width", resize.width());
            }
            if (resize.height() != null) {
                resizeMap.put("height", resize.height());
            }
            root.put("resize", resizeMap);
        }
        if (preserve != null && !preserve.isEmpty()) {
            root.put("preserve", preserve);
        }
        try {
            return JSON_MAPPER.writeValueAsString(root);
        } catch (Exception error) {
            throw new CompressionException(
                    CompressionErrorCodes.UNKNOWN,
                    CompressionException.ErrorScope.ATTACHMENT,
                    "无法构造 TinyPNG 处理参数",
                    error);
        }
    }

    private Mono<Path> writeResponseToTempFile(Flux<DataBuffer> body, long expectedSize, long maxBytes) {
        return Mono.fromCallable(() -> Files.createTempFile("tinyimage-", ".tmp"))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(tempFile -> {
                    var writtenBytes = new AtomicLong(0);
                    Flux<DataBuffer> boundedBody = body.handle((buffer, sink) -> {
                        int readable = buffer.readableByteCount();
                        if (writtenBytes.addAndGet(readable) > maxBytes) {
                            DataBufferUtils.release(buffer);
                            sink.error(responseTooLargeException());
                            return;
                        }
                        sink.next(buffer);
                    });
                    return DataBufferUtils.write(
                                    boundedBody,
                                    tempFile,
                                    StandardOpenOption.CREATE,
                                    StandardOpenOption.TRUNCATE_EXISTING,
                                    StandardOpenOption.WRITE)
                            .then(Mono.fromCallable(() -> verifyDownloadedFile(tempFile, expectedSize, maxBytes))
                                    .subscribeOn(Schedulers.boundedElastic()))
                            .onErrorResume(error -> Mono.fromRunnable(() -> deleteQuietly(tempFile))
                                    .subscribeOn(Schedulers.boundedElastic())
                                    .then(Mono.error(mapFileError(error))))
                            .doOnCancel(() -> deleteQuietly(tempFile));
                });
    }

    private Path verifyDownloadedFile(Path tempFile, long expectedSize, long maxBytes) throws IOException {
        long actualSize = Files.size(tempFile);
        if (actualSize <= 0) {
            deleteQuietly(tempFile);
            throw new CompressionException(
                    CompressionErrorCodes.UPSTREAM_UNAVAILABLE,
                    CompressionException.ErrorScope.JOB,
                    "TinyPNG 返回了空的压缩文件");
        }
        if (actualSize > maxBytes) {
            deleteQuietly(tempFile);
            throw responseTooLargeException();
        }
        if (expectedSize > 0 && actualSize != expectedSize) {
            deleteQuietly(tempFile);
            throw new CompressionException(
                    CompressionErrorCodes.UPSTREAM_UNAVAILABLE,
                    CompressionException.ErrorScope.JOB,
                    "TinyPNG 下载的压缩结果大小不一致");
        }
        return tempFile;
    }

    private static long resolveMaxBytes(long expectedSize, long maxBytes) {
        long cap = maxBytes > 0 ? Math.min(maxBytes, DEFAULT_MAX_DOWNLOAD_BYTES) : DEFAULT_MAX_DOWNLOAD_BYTES;
        if (expectedSize > 0) {
            return Math.min(cap, expectedSize);
        }
        return cap;
    }

    private static CompressionException responseTooLargeException() {
        return new CompressionException(
                CompressionErrorCodes.UPSTREAM_UNAVAILABLE,
                CompressionException.ErrorScope.JOB,
                "TinyPNG 返回的压缩文件超出大小上限");
    }

    private CompressionException mapFileError(Throwable error) {
        if (error instanceof CompressionException compressionException) {
            return compressionException;
        }
        log.warn(
                "Failed while downloading or writing TinyPNG response to temp file ({}): {}",
                error.getClass().getSimpleName(),
                error.getMessage(),
                error);
        if (isTransportFailure(error)) {
            return new CompressionException(
                    CompressionErrorCodes.NETWORK_ERROR,
                    CompressionException.ErrorScope.JOB,
                    "下载 TinyPNG 压缩结果超时或连接中断",
                    error);
        }
        return new CompressionException(
                CompressionErrorCodes.FILE_IO, CompressionException.ErrorScope.ATTACHMENT, "无法保存压缩结果", error);
    }

    private static boolean isTransportFailure(Throwable error) {
        Throwable current = error;
        int depth = 0;
        while (current != null && depth++ < 8) {
            String name = current.getClass().getName();
            if (current instanceof WebClientRequestException
                    || name.startsWith("io.netty.")
                    || name.startsWith("reactor.netty.")
                    || name.startsWith("java.net.")
                    || name.contains("TimeoutException")) {
                return true;
            }
            current = current.getCause();
        }
        return false;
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
            JsonNode root = JSON_MAPPER.readTree(body);
            return root.path("message").asString("");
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

    @Nullable
    private static Integer parsePositiveInt(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            int parsed = Integer.parseInt(value.trim());
            return parsed >= 0 ? parsed : null;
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
        if (value == null || !value.isString()) {
            return null;
        }
        var text = value.asString().trim();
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

    public record ResizeSpec(
            String method,
            @Nullable Integer width,
            @Nullable Integer height) {}

    public record UploadResponse(
            long inputSize,
            @Nullable String inputType,
            long outputSize,
            String outputType,
            int outputWidth,
            int outputHeight,
            URI location,
            @Nullable Integer usageCount) {}

    public record TransformResponse(
            Path file,
            long outputSize,
            @Nullable String outputType,
            @Nullable Integer width,
            @Nullable Integer height,
            @Nullable Integer usageCount) {}

    public record ValidationResponse(
            boolean valid,
            String code,
            String message,
            @Nullable Integer usageCount) {}
}
