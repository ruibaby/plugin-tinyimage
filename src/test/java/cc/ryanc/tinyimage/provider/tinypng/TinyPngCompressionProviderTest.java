package cc.ryanc.tinyimage.provider.tinypng;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cc.ryanc.tinyimage.config.ConfigurationStatus;
import cc.ryanc.tinyimage.config.SecretValueReader;
import cc.ryanc.tinyimage.config.TinyImageSettingsService;
import cc.ryanc.tinyimage.provider.CompressionErrorCodes;
import cc.ryanc.tinyimage.provider.CompressionException;
import cc.ryanc.tinyimage.provider.CompressionOptions;
import cc.ryanc.tinyimage.provider.CompressionRequest;
import cc.ryanc.tinyimage.provider.ProviderQuotaTracker;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import reactor.core.publisher.Mono;

class TinyPngCompressionProviderTest {

    private TinyPngClient client;

    private TinyImageSettingsService settingsService;

    private SecretValueReader secretReader;

    private ProviderQuotaTracker quotaTracker;

    private TinyPngCompressionProvider provider;

    @BeforeEach
    void setUp() {
        client = mock(TinyPngClient.class);
        settingsService = mock(TinyImageSettingsService.class);
        secretReader = mock(SecretValueReader.class);
        quotaTracker = new ProviderQuotaTracker();
        provider = new TinyPngCompressionProvider(client, settingsService, secretReader, quotaTracker);
    }

    @Test
    void checksConfigurationFromNestedProviderSettingsAndTestsConnection() {
        var tinyPngSettings = new TinyPngSettings();
        tinyPngSettings.setApiKeySecretName("tinypng-secret");
        tinyPngSettings.setMonthlyQuotaLimit(500);
        when(settingsService.getProviderSettings(eq("tinypng"), eq(TinyPngSettings.class), any()))
                .thenReturn(Mono.just(tinyPngSettings));
        when(secretReader.read("tinypng-secret", "apiKey"))
                .thenReturn(Mono.just(new SecretValueReader.SecretLookup("live-key", ConfigurationStatus.READY)));
        when(client.validate("live-key"))
                .thenReturn(Mono.just(new TinyPngClient.ValidationResponse(true, "ok", "验证通过", 18)));

        var health = provider.checkConfiguration().block();
        assertThat(health).isNotNull();
        assertThat(health.isReady()).isTrue();

        var testResult = provider.testConnection().block();
        assertThat(testResult).isNotNull();
        assertThat(testResult.ok()).isTrue();
        assertThat(testResult.usageCount()).isEqualTo(18);
        assertThat(testResult.monthlyQuotaLimit()).isEqualTo(500);
        assertThat(quotaTracker.latestForMonth("tinypng", testResult.usageMonth()))
                .isPresent()
                .get()
                .extracting(ProviderQuotaTracker.ObservedUsage::usageCount)
                .isEqualTo(18);
    }

    @Test
    void computesResizeSpecOnlyWhenImageExceedsBounds() {
        var bothBounds = new CompressionOptions(true, 1920, 1080, Set.of());
        assertThat(TinyPngCompressionProvider.buildResizeSpec(bothBounds, 1200, 800))
                .isNull();
        assertThat(TinyPngCompressionProvider.buildResizeSpec(bothBounds, 2500, 1000))
                .isEqualTo(new TinyPngClient.ResizeSpec("fit", 1920, 1080));

        var widthOnly = new CompressionOptions(true, 1600, null, Set.of());
        assertThat(TinyPngCompressionProvider.buildResizeSpec(widthOnly, 2000, 1000))
                .isEqualTo(new TinyPngClient.ResizeSpec("scale", 1600, null));

        var heightOnly = new CompressionOptions(true, null, 1200, Set.of());
        assertThat(TinyPngCompressionProvider.buildResizeSpec(heightOnly, 1000, 1500))
                .isEqualTo(new TinyPngClient.ResizeSpec("scale", null, 1200));
    }

    @Test
    void stripsLocationPreserveMetadataForPngImages() {
        var options = new CompressionOptions(false, null, null, Set.of("copyright", "creation", "location"));

        assertThat(TinyPngCompressionProvider.buildPreserveFields(options, "image/png"))
                .containsExactly("copyright", "creation");
        assertThat(TinyPngCompressionProvider.buildPreserveFields(options, "image/jpeg"))
                .containsExactly("copyright", "creation", "location");
    }

    @Test
    void rejectsTransformResultWhenContentTypeOrMagicBytesMismatchAndDeletesTempFile(@TempDir Path tempDir)
            throws IOException {
        var tinyPngSettings = new TinyPngSettings();
        tinyPngSettings.setApiKeySecretName("tinypng-secret");
        when(settingsService.getProviderSettings(eq("tinypng"), eq(TinyPngSettings.class), any()))
                .thenReturn(Mono.just(tinyPngSettings));
        when(secretReader.read("tinypng-secret", "apiKey"))
                .thenReturn(Mono.just(new SecretValueReader.SecretLookup("live-key", ConfigurationStatus.READY)));

        var source = tempDir.resolve("src.png");
        Files.write(source, new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4});
        var location = URI.create("https://api.tinify.com/output/xyz");
        when(client.upload(source, "image/png", "live-key"))
                .thenReturn(Mono.just(new TinyPngClient.UploadResponse(
                        1000L, "image/png", 500L, "image/png", 2000, 1000, location, 1)));

        // Case 1: Content-Type mismatch
        var wrongTypeFile = Files.createTempFile(tempDir, "wrong-type-", ".tmp");
        Files.write(wrongTypeFile, new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x00});
        when(client.transformAndDownload(eq(location), eq("live-key"), any(), any(), anyLong()))
                .thenReturn(
                        Mono.just(new TinyPngClient.TransformResponse(wrongTypeFile, 4L, "image/jpeg", 1000, 500, 2)));

        var req = new CompressionRequest(
                "att-1", "src.png", "image/png", source, 1000L, new CompressionOptions(true, 1000, 1000, Set.of()));
        assertThatThrownBy(() -> provider.compress(req).block())
                .isInstanceOfSatisfying(
                        CompressionException.class,
                        err -> assertThat(err.getCode()).isEqualTo(CompressionErrorCodes.FORMAT_CHANGED));
        assertThat(wrongTypeFile).doesNotExist();

        // Case 2: Content-Type claims PNG, but file magic bytes are JPEG
        var wrongMagicFile = Files.createTempFile(tempDir, "wrong-magic-", ".tmp");
        Files.write(wrongMagicFile, new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x00});
        when(client.transformAndDownload(eq(location), eq("live-key"), any(), any(), anyLong()))
                .thenReturn(
                        Mono.just(new TinyPngClient.TransformResponse(wrongMagicFile, 4L, "image/png", 1000, 500, 3)));

        assertThatThrownBy(() -> provider.compress(req).block())
                .isInstanceOfSatisfying(
                        CompressionException.class,
                        err -> assertThat(err.getCode()).isEqualTo(CompressionErrorCodes.FORMAT_CHANGED));
        assertThat(wrongMagicFile).doesNotExist();
    }

    @Test
    void skipsStep2DownloadWhenNotImprovedAndNoResizeEvenWithPreserveMetadata(@TempDir Path tempDir)
            throws IOException {
        var tinyPngSettings = new TinyPngSettings();
        tinyPngSettings.setApiKeySecretName("tinypng-secret");
        when(settingsService.getProviderSettings(eq("tinypng"), eq(TinyPngSettings.class), any()))
                .thenReturn(Mono.just(tinyPngSettings));
        when(secretReader.read("tinypng-secret", "apiKey"))
                .thenReturn(Mono.just(new SecretValueReader.SecretLookup("live-key", ConfigurationStatus.READY)));

        var source = tempDir.resolve("src.png");
        Files.write(source, new byte[] {1, 2, 3, 4});
        var location = URI.create("https://api.tinify.com/output/not-smaller");
        when(client.upload(source, "image/png", "live-key"))
                .thenReturn(Mono.just(new TinyPngClient.UploadResponse(
                        1000L, "image/png", 1050L, "image/png", 800, 600, location, 5)));

        var req = new CompressionRequest(
                "att-1",
                "src.png",
                "image/png",
                source,
                1000L,
                new CompressionOptions(false, null, null, Set.of("copyright", "creation", "location")));
        var result = provider.compress(req).block();

        assertThat(result).isNotNull();
        assertThat(result.improved()).isFalse();
        assertThat(result.compressedFile()).isNull();
        verify(client, never()).transformAndDownload(any(), any(), any(), any(), anyLong());
        verify(client, never()).download(any(), any(), anyLong(), anyLong());
    }
}
