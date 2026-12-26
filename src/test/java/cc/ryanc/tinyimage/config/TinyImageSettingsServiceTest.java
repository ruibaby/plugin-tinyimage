package cc.ryanc.tinyimage.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import cc.ryanc.tinyimage.provider.tinypng.TinyPngSettings;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.extension.Secret;
import run.halo.app.plugin.ReactiveSettingFetcher;
import tools.jackson.databind.json.JsonMapper;

class TinyImageSettingsServiceTest {

    private ReactiveSettingFetcher settingFetcher;

    private ReactiveExtensionClient client;

    private TinyImageSettingsService service;

    private SecretValueReader secretReader;

    @BeforeEach
    void setUp() {
        settingFetcher = mock(ReactiveSettingFetcher.class);
        client = mock(ReactiveExtensionClient.class);
        service = new TinyImageSettingsService(settingFetcher);
        secretReader = new SecretValueReader(client);
    }

    @Test
    void readsApiKeyFromSecretStringDataAndBinaryData() {
        var stringSecret = new Secret();
        stringSecret.setStringData(Map.of("apiKey", "  key-123  "));
        when(client.fetch(Secret.class, "my-secret")).thenReturn(Mono.just(stringSecret));

        var lookup1 = secretReader.read("my-secret", "apiKey").block();
        assertThat(lookup1).isNotNull();
        assertThat(lookup1.status()).isEqualTo(ConfigurationStatus.READY);
        assertThat(lookup1.value()).isEqualTo("key-123");

        var binarySecret = new Secret();
        binarySecret.setData(Map.of("apiKey", "key-456".getBytes(StandardCharsets.UTF_8)));
        when(client.fetch(Secret.class, "bin-secret")).thenReturn(Mono.just(binarySecret));

        var lookup2 = secretReader.read("bin-secret", "apiKey").block();
        assertThat(lookup2).isNotNull();
        assertThat(lookup2.value()).isEqualTo("key-456");
    }

    @Test
    void failsClosedForMissingInvalidOrUnreadableSecrets() {
        when(client.fetch(Secret.class, "missing")).thenReturn(Mono.empty());
        assertThat(secretReader.read("missing", "apiKey").block().status())
                .isEqualTo(ConfigurationStatus.SECRET_MISSING);

        var invalid = new Secret();
        invalid.setStringData(Map.of("apiKey", " "));
        when(client.fetch(Secret.class, "invalid")).thenReturn(Mono.just(invalid));
        assertThat(secretReader.read("invalid", "apiKey").block().status())
                .isEqualTo(ConfigurationStatus.SECRET_INVALID);

        when(client.fetch(Secret.class, "error")).thenReturn(Mono.error(new RuntimeException("boom")));
        assertThat(secretReader.read("error", "apiKey").block().status())
                .isEqualTo(ConfigurationStatus.SECRET_READ_FAILED);

        assertThat(secretReader.read(null, "apiKey").block().status()).isEqualTo(ConfigurationStatus.NOT_CONFIGURED);
    }

    @Test
    void normalizesSettingsAndFallsBackToFailClosedDefaults() {
        var raw = new TinyImageSettings();
        raw.setProvider("  ");
        raw.setMaxConcurrency(99);
        raw.setBackupRetentionDays(-10);
        raw.setMinFileSizeKb(-50);
        raw.setExcludedPolicyNames(List.of(" policy-a ", "policy-a", " ", "policy-b"));
        raw.setExcludedGroupNames(List.of(" group-1 ", "", "group-1"));
        raw.setEnabledMediaTypes(List.of(" IMAGE/PNG ", "image/png", "image/jpeg; charset=utf-8"));
        raw.setResizeEnabled(true);
        raw.setMaxWidth(1920);
        raw.setMaxHeight(0);
        raw.setPreserveMetadata(List.of("Copyright", "unknown", "creation"));
        when(settingFetcher.fetch("basic", TinyImageSettings.class)).thenReturn(Mono.just(raw));

        var normalized = service.getSettings().block();

        assertThat(normalized).isNotNull();
        assertThat(normalized.getProvider()).isEqualTo("tinypng");
        assertThat(normalized.getMaxConcurrency()).isEqualTo(4);
        assertThat(normalized.getBackupRetentionDays()).isEqualTo(0);
        assertThat(normalized.getMinFileSizeKb()).isEqualTo(0);
        assertThat(normalized.getExcludedPolicyNames()).containsExactly("policy-a", "policy-b");
        assertThat(normalized.getExcludedGroupNames()).containsExactly("group-1");
        assertThat(normalized.isPolicyExcluded("policy-a")).isTrue();
        assertThat(normalized.isGroupExcluded("group-1")).isTrue();
        assertThat(normalized.getEnabledMediaTypes()).containsExactly("image/png", "image/jpeg");
        assertThat(normalized.getMaxWidth()).isEqualTo(1920);
        assertThat(normalized.getMaxHeight()).isNull();
        assertThat(normalized.getPreserveMetadata()).containsExactly("copyright", "creation");

        var options = normalized.toCompressionOptions();
        assertThat(options.resizeEnabled()).isTrue();
        assertThat(options.maxWidth()).isEqualTo(1920);
        assertThat(options.maxHeight()).isNull();
        assertThat(options.preserveMetadata()).containsExactlyInAnyOrder("copyright", "creation");

        when(settingFetcher.fetch("basic", TinyImageSettings.class))
                .thenReturn(Mono.error(new RuntimeException("bad")));
        var fallback = service.getSettings().block();
        assertThat(fallback).isNotNull();
        assertThat(fallback.isAutoCompress()).isFalse();
        assertThat(fallback.isBackupOriginal()).isTrue();
        assertThat(fallback.getPreserveMetadata()).containsExactly("copyright", "creation", "location");

        var explicitEmpty = new TinyImageSettings();
        explicitEmpty.setPreserveMetadata(List.of());
        when(settingFetcher.fetch("basic", TinyImageSettings.class)).thenReturn(Mono.just(explicitEmpty));
        var normalizedEmpty = service.getSettings().block();
        assertThat(normalizedEmpty).isNotNull();
        assertThat(normalizedEmpty.getPreserveMetadata()).isEmpty();
    }

    @Test
    void readsNestedProviderSettingsFromBasicFormKitGroup() {
        var json = JsonMapper.shared().readTree("""
                        {
                          "provider": "tinypng",
                          "tinypng": {
                            "apiKeySecretName": "secret-tinypng",
                            "monthlyQuotaLimit": 1000,
                            "extraField": "ignored"
                          }
                        }
                        """);
        when(settingFetcher.getSettingValue("basic")).thenReturn(Mono.just(json));

        var tinyPng = service.getProviderSettings("tinypng", TinyPngSettings.class, new TinyPngSettings())
                .block();
        assertThat(tinyPng).isNotNull();
        assertThat(tinyPng.getApiKeySecretName()).isEqualTo("secret-tinypng");
        assertThat(tinyPng.getMonthlyQuotaLimit()).isEqualTo(1000);

        var missingProvider = service.getProviderSettings("other", TinyPngSettings.class, new TinyPngSettings())
                .block();
        assertThat(missingProvider).isNotNull();
        assertThat(missingProvider.getApiKeySecretName()).isNull();
        assertThat(missingProvider.getMonthlyQuotaLimit()).isEqualTo(500);
    }
}
