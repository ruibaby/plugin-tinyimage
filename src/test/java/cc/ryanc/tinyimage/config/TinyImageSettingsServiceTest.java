package cc.ryanc.tinyimage.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.extension.Secret;
import run.halo.app.plugin.ReactiveSettingFetcher;

class TinyImageSettingsServiceTest {

    private ReactiveSettingFetcher settingFetcher;

    private ReactiveExtensionClient client;

    private TinyImageSettingsService service;

    @BeforeEach
    void setUp() {
        settingFetcher = mock(ReactiveSettingFetcher.class);
        client = mock(ReactiveExtensionClient.class);
        service = new TinyImageSettingsService(settingFetcher, client);
    }

    @Test
    void readsApiKeyFromSecretStringData() {
        var settings = settings("my-secret");
        var secret = new Secret();
        secret.setStringData(Map.of("apiKey", "  key-123  "));
        when(client.fetch(Secret.class, "my-secret")).thenReturn(Mono.just(secret));

        assertThat(service.checkSecretConfiguration(settings).block()).isEqualTo(ConfigurationStatus.READY);
        assertThat(service.requireApiKey(settings).block()).isEqualTo("key-123");
    }

    @Test
    void readsApiKeyFromSecretBinaryData() {
        var settings = settings("my-secret");
        var secret = new Secret();
        secret.setData(Map.of("apiKey", "key-456".getBytes(StandardCharsets.UTF_8)));
        when(client.fetch(Secret.class, "my-secret")).thenReturn(Mono.just(secret));

        assertThat(service.requireApiKey(settings).block()).isEqualTo("key-456");
    }

    @Test
    void failsClosedForMissingInvalidOrUnreadableSecrets() {
        var missing = settings("missing");
        when(client.fetch(Secret.class, "missing")).thenReturn(Mono.empty());
        assertThat(service.checkSecretConfiguration(missing).block()).isEqualTo(ConfigurationStatus.SECRET_MISSING);

        var invalid = settings("invalid");
        var secret = new Secret();
        secret.setStringData(Map.of("apiKey", " "));
        when(client.fetch(Secret.class, "invalid")).thenReturn(Mono.just(secret));
        assertThat(service.checkSecretConfiguration(invalid).block()).isEqualTo(ConfigurationStatus.SECRET_INVALID);

        var error = settings("error");
        when(client.fetch(Secret.class, "error")).thenReturn(Mono.error(new RuntimeException("boom")));
        assertThat(service.checkSecretConfiguration(error).block()).isEqualTo(ConfigurationStatus.SECRET_READ_FAILED);

        assertThat(service.checkSecretConfiguration(settings(null)).block())
                .isEqualTo(ConfigurationStatus.NOT_CONFIGURED);
    }

    @Test
    void normalizesSettingsAndFallsBackToFailClosedDefaults() {
        var raw = new TinyImageSettings();
        raw.setProvider("  ");
        raw.setMaxConcurrency(99);
        when(settingFetcher.fetch("basic", TinyImageSettings.class)).thenReturn(Mono.just(raw));

        var normalized = service.getSettings().block();

        assertThat(normalized).isNotNull();
        assertThat(normalized.getProvider()).isEqualTo("tinypng");
        assertThat(normalized.getMaxConcurrency()).isEqualTo(4);

        when(settingFetcher.fetch("basic", TinyImageSettings.class))
                .thenReturn(Mono.error(new RuntimeException("bad")));
        var fallback = service.getSettings().block();
        assertThat(fallback).isNotNull();
        assertThat(fallback.isAutoCompress()).isFalse();
    }

    private static TinyImageSettings settings(String secretName) {
        var settings = new TinyImageSettings();
        settings.setApiKeySecretName(secretName);
        return settings;
    }
}
