package cc.ryanc.tinyimage.provider.tinypng;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import cc.ryanc.tinyimage.config.ConfigurationStatus;
import cc.ryanc.tinyimage.config.SecretValueReader;
import cc.ryanc.tinyimage.config.TinyImageSettings;
import cc.ryanc.tinyimage.config.TinyImageSettingsService;
import cc.ryanc.tinyimage.provider.CompressionOptions;
import cc.ryanc.tinyimage.provider.ProviderQuotaTracker;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
    void checksConfigurationWithLegacySecretFallbackAndTestsConnection() {
        var emptyTinyPng = new TinyPngSettings();
        var legacyBasic = new TinyImageSettings();
        legacyBasic.setApiKeySecretName("legacy-secret");
        when(settingsService.getGroupSettings(eq("tinypng"), eq(TinyPngSettings.class), any()))
                .thenReturn(Mono.just(emptyTinyPng));
        when(settingsService.getSettings()).thenReturn(Mono.just(legacyBasic));
        when(secretReader.read("legacy-secret", "apiKey"))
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
}
