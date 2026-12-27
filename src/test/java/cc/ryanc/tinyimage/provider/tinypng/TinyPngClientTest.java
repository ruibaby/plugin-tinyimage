package cc.ryanc.tinyimage.provider.tinypng;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cc.ryanc.tinyimage.provider.CompressionErrorCodes;
import cc.ryanc.tinyimage.provider.CompressionException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

class TinyPngClientTest {

    private static final String API_KEY = "test-api-key";

    private static final String UPLOAD_BODY = """
            {
              "input": {"size": 10, "type": "image/png"},
              "output": {"size": 7, "type": "image/png", "width": 100, "height": 50}
            }
            """;

    private HttpServer server;

    private URI baseUri;

    private final AtomicReference<StubResponse> uploadResponse = new AtomicReference<>();

    private final AtomicReference<StubResponse> downloadResponse = new AtomicReference<>();

    private final AtomicReference<String> uploadAuthorization = new AtomicReference<>();

    private final AtomicReference<String> downloadAuthorization = new AtomicReference<>();

    private final AtomicReference<byte[]> uploadBody = new AtomicReference<>();

    private final AtomicReference<String> transformBody = new AtomicReference<>();

    private Path sourceFile;

    @BeforeEach
    void setUp() throws IOException {
        uploadResponse.set(
                StubResponse.json(200, UPLOAD_BODY, Map.of("Location", "/output/abc", "Compression-Count", "42")));
        downloadResponse.set(StubResponse.raw(200, new byte[] {1, 2, 3, 4, 5, 6, 7}));
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        baseUri = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        sourceFile = Files.createTempFile("tinyimage-source-", ".png");
        Files.write(sourceFile, new byte[] {0, 1, 2, 3, 4, 5, 6, 7, 8, 9});
    }

    @AfterEach
    void tearDown() throws IOException {
        server.stop(0);
        Files.deleteIfExists(sourceFile);
    }

    @Test
    void uploadsWithBasicAuthAndDownloadsCompressedResult() throws IOException {
        var client = new TinyPngClient(baseUri);

        var upload = client.upload(sourceFile, "image/png", API_KEY).block();

        assertThat(upload).isNotNull();
        assertThat(upload.inputSize()).isEqualTo(10);
        assertThat(upload.outputSize()).isEqualTo(7);
        assertThat(upload.outputType()).isEqualTo("image/png");
        assertThat(upload.outputWidth()).isEqualTo(100);
        assertThat(upload.outputHeight()).isEqualTo(50);
        assertThat(upload.usageCount()).isEqualTo(42);
        assertThat(upload.location()).isEqualTo(URI.create(baseUri + "/output/abc"));
        assertThat(uploadAuthorization.get()).isEqualTo(basicAuth("api", API_KEY));
        assertThat(uploadBody.get()).containsExactly(0, 1, 2, 3, 4, 5, 6, 7, 8, 9);

        var downloaded =
                client.download(upload.location(), API_KEY, upload.outputSize()).block();

        assertThat(downloaded).isNotNull();
        assertThat(Files.readAllBytes(downloaded)).containsExactly(1, 2, 3, 4, 5, 6, 7);
        assertThat(downloadAuthorization.get()).isEqualTo(basicAuth("api", API_KEY));
        Files.deleteIfExists(downloaded);
    }

    @Test
    void validatesApiKeyWithoutConsumingQuota() {
        var client = new TinyPngClient(baseUri);
        uploadResponse.set(StubResponse.json(
                400,
                "{\"error\":\"InputMissing\",\"message\":\"Input file is empty\"}",
                Map.of("Compression-Count", "37")));

        var ok = client.validate(API_KEY).block();
        assertThat(ok).isNotNull();
        assertThat(ok.valid()).isTrue();
        assertThat(ok.code()).isEqualTo("ok");
        assertThat(ok.usageCount()).isEqualTo(37);

        uploadResponse.set(StubResponse.json(401, "{\"message\":\"Unauthorized\"}"));
        var invalid = client.validate(API_KEY).block();
        assertThat(invalid).isNotNull();
        assertThat(invalid.valid()).isFalse();
        assertThat(invalid.code()).isEqualTo(CompressionErrorCodes.INVALID_API_KEY);

        uploadResponse.set(
                StubResponse.json(429, "{\"message\":\"Monthly limit exceeded\"}", Map.of("Compression-Count", "500")));
        var quota = client.validate(API_KEY).block();
        assertThat(quota).isNotNull();
        assertThat(quota.valid()).isFalse();
        assertThat(quota.code()).isEqualTo(CompressionErrorCodes.QUOTA_EXHAUSTED);
        assertThat(quota.usageCount()).isEqualTo(500);
    }

    @Test
    void transformsAndDownloadsWithResizeAndPreserveHeaders() throws IOException {
        var client = new TinyPngClient(baseUri);
        downloadResponse.set(new StubResponse(
                200,
                new byte[] {1, 2, 3, 4, 5},
                Map.of(
                        "Content-Type",
                        "image/jpeg",
                        "Image-Width",
                        "800",
                        "Image-Height",
                        "600",
                        "Compression-Count",
                        "43")));

        var result = client.transformAndDownload(
                        baseUri.resolve("/output/abc"),
                        API_KEY,
                        new TinyPngClient.ResizeSpec("fit", 800, 600),
                        List.of("copyright", "creation"))
                .block();

        assertThat(result).isNotNull();
        assertThat(result.outputSize()).isEqualTo(5);
        assertThat(result.width()).isEqualTo(800);
        assertThat(result.height()).isEqualTo(600);
        assertThat(result.usageCount()).isEqualTo(43);
        assertThat(transformBody.get()).contains("\"method\":\"fit\"").contains("\"copyright\"");
        Files.deleteIfExists(result.file());
    }

    @Test
    void mapsInvalidApiKey() {
        uploadResponse.set(StubResponse.json(401, "{\"message\":\"Unauthorized\"}"));

        assertCompressionError(
                () -> new TinyPngClient(baseUri)
                        .upload(sourceFile, "image/png", API_KEY)
                        .block(),
                CompressionErrorCodes.INVALID_API_KEY);
    }

    @Test
    void mapsQuotaExhaustedAndRateLimited() {
        uploadResponse.set(StubResponse.json(429, "{\"message\":\"Your monthly limit is exhausted\"}"));
        assertCompressionError(
                () -> new TinyPngClient(baseUri)
                        .upload(sourceFile, "image/png", API_KEY)
                        .block(),
                CompressionErrorCodes.QUOTA_EXHAUSTED);

        uploadResponse.set(StubResponse.json(429, "{\"message\":\"Too many requests\"}"));
        assertCompressionError(
                () -> new TinyPngClient(baseUri)
                        .upload(sourceFile, "image/png", API_KEY)
                        .block(),
                CompressionErrorCodes.RATE_LIMITED);
    }

    @Test
    void mapsInvalidImageUnsupportedMediaTypeAndUpstreamFailures() {
        uploadResponse.set(StubResponse.json(400, "{\"message\":\"Bad image\"}"));
        assertCompressionError(
                () -> new TinyPngClient(baseUri)
                        .upload(sourceFile, "image/png", API_KEY)
                        .block(),
                CompressionErrorCodes.INVALID_IMAGE);

        uploadResponse.set(StubResponse.json(415, "{\"message\":\"Unsupported\"}"));
        assertCompressionError(
                () -> new TinyPngClient(baseUri)
                        .upload(sourceFile, "image/png", API_KEY)
                        .block(),
                CompressionErrorCodes.UNSUPPORTED_MEDIA_TYPE);

        uploadResponse.set(StubResponse.json(503, "{\"message\":\"Unavailable\"}"));
        assertCompressionError(
                () -> new TinyPngClient(baseUri)
                        .upload(sourceFile, "image/png", API_KEY)
                        .block(),
                CompressionErrorCodes.UPSTREAM_UNAVAILABLE);

        uploadResponse.set(StubResponse.json(200, "not-json"));
        assertCompressionError(
                () -> new TinyPngClient(baseUri)
                        .upload(sourceFile, "image/png", API_KEY)
                        .block(),
                CompressionErrorCodes.UPSTREAM_UNAVAILABLE);
    }

    @Test
    void rejectsCrossOriginResultLocation() {
        uploadResponse.set(StubResponse.json(
                200, UPLOAD_BODY, Map.of("Location", "https://evil.example/output/abc", "Compression-Count", "1")));

        assertCompressionError(
                () -> new TinyPngClient(baseUri)
                        .upload(sourceFile, "image/png", API_KEY)
                        .block(),
                CompressionErrorCodes.UPSTREAM_UNAVAILABLE);
    }

    @Test
    void mapsExpiredResultAndDownloadSizeMismatch() {
        var client = new TinyPngClient(baseUri);
        downloadResponse.set(StubResponse.json(404, "{\"message\":\"Not found\"}"));

        assertCompressionError(
                () -> client.download(baseUri.resolve("/output/abc"), API_KEY, 7)
                        .block(),
                CompressionErrorCodes.RESULT_EXPIRED);

        downloadResponse.set(StubResponse.raw(200, new byte[] {1, 2, 3}));
        assertCompressionError(
                () -> client.download(baseUri.resolve("/output/abc"), API_KEY, 7)
                        .block(),
                CompressionErrorCodes.UPSTREAM_UNAVAILABLE);

        downloadResponse.set(StubResponse.raw(200, new byte[128]));
        assertCompressionError(
                () -> client.transformAndDownload(baseUri.resolve("/output/abc"), API_KEY, null, List.of(), 32L)
                        .block(),
                CompressionErrorCodes.UPSTREAM_UNAVAILABLE);
    }

    @Test
    void mapsTransportFailuresDuringDownloadAsNetworkErrorRatherThanFileIo() {
        var closedBaseUri = URI.create("http://127.0.0.1:1");
        var client = new TinyPngClient(closedBaseUri);

        assertCompressionError(
                () -> client.download(closedBaseUri.resolve("/output/abc"), API_KEY, 7)
                        .block(),
                CompressionErrorCodes.NETWORK_ERROR);
    }

    @Test
    void retriesTransformAndDownloadAfterPrematureCloseDuringResponse() throws Exception {
        var attempts = new AtomicInteger(0);
        try (var rawServer = new ServerSocket(0, 10, java.net.InetAddress.getLoopbackAddress())) {
            var serverThread = new Thread(() -> {
                while (!rawServer.isClosed()) {
                    try (var socket = rawServer.accept()) {
                        var in = socket.getInputStream();
                        var buf = new byte[4096];
                        in.read(buf);
                        int attempt = attempts.incrementAndGet();
                        var out = socket.getOutputStream();
                        if (attempt <= 2) {
                            // Declare 10 bytes, send 3 bytes, then abruptly close TCP socket mid-response!
                            var partial = "HTTP/1.1 200 OK\r\n"
                                    + "Content-Type: image/png\r\n"
                                    + "Content-Length: 10\r\n"
                                    + "Connection: close\r\n\r\n";
                            out.write(partial.getBytes(StandardCharsets.US_ASCII));
                            out.write(new byte[] {1, 2, 3});
                            out.flush();
                        } else {
                            byte[] body = new byte[] {1, 2, 3, 4, 5, 6, 7};
                            var full = "HTTP/1.1 200 OK\r\n"
                                    + "Content-Type: image/png\r\n"
                                    + "Image-Width: 800\r\n"
                                    + "Image-Height: 600\r\n"
                                    + "Compression-Count: 44\r\n"
                                    + "Content-Length: " + body.length + "\r\n"
                                    + "Connection: close\r\n\r\n";
                            out.write(full.getBytes(StandardCharsets.US_ASCII));
                            out.write(body);
                            out.flush();
                        }
                    } catch (IOException ignored) {
                        // Server closed at end of test.
                    }
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();

            var flakyUri = URI.create("http://127.0.0.1:" + rawServer.getLocalPort());
            var client = new TinyPngClient(flakyUri);
            try {
                var result = client.transformAndDownload(
                                flakyUri.resolve("/output/flaky"), API_KEY, null, List.of("copyright"))
                        .block();
                assertThat(result).isNotNull();
                assertThat(attempts.get()).isEqualTo(3);
                assertThat(result.outputSize()).isEqualTo(7);
                assertThat(result.width()).isEqualTo(800);
                assertThat(result.height()).isEqualTo(600);
                assertThat(result.usageCount()).isEqualTo(44);
                assertThat(Files.readAllBytes(result.file())).containsExactly(1, 2, 3, 4, 5, 6, 7);
                Files.deleteIfExists(result.file());
            } finally {
                client.destroy();
            }
        }
    }

    @Test
    void doesNotRetryResizeTransformAfterMidStreamDisconnectToProtectQuota() throws Exception {
        var attempts = new AtomicInteger(0);
        try (var rawServer = new ServerSocket(0, 10, java.net.InetAddress.getLoopbackAddress())) {
            var serverThread = new Thread(() -> {
                while (!rawServer.isClosed()) {
                    try (var socket = rawServer.accept()) {
                        var in = socket.getInputStream();
                        var buf = new byte[4096];
                        in.read(buf);
                        attempts.incrementAndGet();
                        var out = socket.getOutputStream();
                        var partial = "HTTP/1.1 200 OK\r\n"
                                + "Content-Type: image/png\r\n"
                                + "Content-Length: 10\r\n"
                                + "Connection: close\r\n\r\n";
                        out.write(partial.getBytes(StandardCharsets.US_ASCII));
                        out.write(new byte[] {1, 2, 3});
                        out.flush();
                    } catch (IOException ignored) {
                        // Server closed at end of test.
                    }
                }
            });
            serverThread.setDaemon(true);
            serverThread.start();

            var flakyUri = URI.create("http://127.0.0.1:" + rawServer.getLocalPort());
            var client = new TinyPngClient(flakyUri);
            try {
                assertCompressionError(
                        () -> client.transformAndDownload(
                                        flakyUri.resolve("/output/resize"),
                                        API_KEY,
                                        new TinyPngClient.ResizeSpec("fit", 1024, 1024),
                                        List.of())
                                .block(),
                        CompressionErrorCodes.NETWORK_ERROR);
                assertThat(attempts.get()).isEqualTo(1);
            } finally {
                client.destroy();
            }
        }
    }

    @Test
    void validateReturnsStructuredFailureOnTransportError() {
        var closedBaseUri = URI.create("http://127.0.0.1:1");
        var client = new TinyPngClient(closedBaseUri);
        try {
            var result = client.validate(API_KEY).block();
            assertThat(result).isNotNull();
            assertThat(result.valid()).isFalse();
            assertThat(result.code()).isEqualTo(CompressionErrorCodes.NETWORK_ERROR);
        } finally {
            client.destroy();
        }
    }

    @Test
    void allowsOnlyPrivateBaseUrlOverride() {
        var defaultClient = new TinyPngClient(
                new MockEnvironment().withProperty("tinyimage.tinypng.base-url", "https://example.com"));
        assertThat(ReflectionTestUtils.getField(defaultClient, "baseUri")).isEqualTo(TinyPngClient.DEFAULT_BASE_URI);

        var invalidClient =
                new TinyPngClient(new MockEnvironment().withProperty("tinyimage.tinypng.base-url", "not a uri"));
        assertThat(ReflectionTestUtils.getField(invalidClient, "baseUri")).isEqualTo(TinyPngClient.DEFAULT_BASE_URI);

        var overrideClient = new TinyPngClient(
                new MockEnvironment().withProperty("tinyimage.tinypng.base-url", "http://127.0.0.1:18080"));
        assertThat(ReflectionTestUtils.getField(overrideClient, "baseUri"))
                .isEqualTo(URI.create("http://127.0.0.1:18080"));
    }

    private void handle(HttpExchange exchange) throws IOException {
        if ("/shrink".equals(exchange.getRequestURI().getPath())) {
            uploadAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            uploadBody.set(exchange.getRequestBody().readAllBytes());
            writeResponse(exchange, uploadResponse.get());
            return;
        }
        if (exchange.getRequestURI().getPath().startsWith("/output/")) {
            downloadAuthorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            if ("POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                transformBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            }
            writeResponse(exchange, downloadResponse.get());
            return;
        }
        writeResponse(exchange, StubResponse.json(404, "{}"));
    }

    private static void writeResponse(HttpExchange exchange, StubResponse response) throws IOException {
        response.headers()
                .forEach((name, value) -> exchange.getResponseHeaders().add(name, value));
        exchange.getResponseHeaders().set("Content-Type", response.contentType());
        exchange.sendResponseHeaders(response.status(), response.body().length);
        try (var output = exchange.getResponseBody()) {
            output.write(response.body());
        }
    }

    private static void assertCompressionError(ThrowingRunnable action, String expectedCode) {
        assertThatThrownBy(action::run)
                .isInstanceOfSatisfying(
                        CompressionException.class,
                        error -> assertThat(error.getCode()).isEqualTo(expectedCode));
    }

    private static String basicAuth(String username, String password) {
        var credentials = username + ":" + password;
        return "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private record StubResponse(int status, byte[] body, Map<String, String> headers) {

        static StubResponse json(int status, String body) {
            return json(status, body, Map.of());
        }

        static StubResponse json(int status, String body, Map<String, String> headers) {
            return new StubResponse(status, body.getBytes(StandardCharsets.UTF_8), headers);
        }

        static StubResponse raw(int status, byte[] body) {
            return new StubResponse(status, body, Map.of());
        }

        String contentType() {
            return headers.containsKey("Content-Type") ? headers.get("Content-Type") : "application/json";
        }
    }
}
