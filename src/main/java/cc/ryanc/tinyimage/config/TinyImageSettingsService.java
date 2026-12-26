package cc.ryanc.tinyimage.config;

import cc.ryanc.tinyimage.provider.CompressionException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.extension.Secret;
import run.halo.app.plugin.ReactiveSettingFetcher;

@Slf4j
@Service
@RequiredArgsConstructor
public class TinyImageSettingsService {

    public static final String SETTING_GROUP = "basic";

    public static final String API_KEY_FIELD = "apiKey";

    private final ReactiveSettingFetcher settingFetcher;

    private final ReactiveExtensionClient client;

    public Mono<TinyImageSettings> getSettings() {
        return settingFetcher
                .fetch(SETTING_GROUP, TinyImageSettings.class)
                .map(this::normalize)
                .defaultIfEmpty(TinyImageSettings.failClosedDefaults())
                .onErrorResume(error -> {
                    log.warn("Failed to read TinyImage settings; using fail-closed defaults");
                    return Mono.just(TinyImageSettings.failClosedDefaults());
                });
    }

    public Mono<ConfigurationStatus> checkSecretConfiguration(TinyImageSettings settings) {
        return lookupApiKey(settings).map(ApiKeyLookup::status);
    }

    public Mono<String> requireApiKey(TinyImageSettings settings) {
        return lookupApiKey(settings).flatMap(lookup -> {
            if (lookup.status().isReady() && lookup.value() != null) {
                return Mono.just(lookup.value());
            }
            return Mono.error(new CompressionException(
                    lookup.status().getCode(), CompressionException.ErrorScope.JOB, messageFor(lookup.status())));
        });
    }

    private Mono<ApiKeyLookup> lookupApiKey(TinyImageSettings settings) {
        var secretName = settings.getApiKeySecretName();
        if (!StringUtils.hasText(secretName)) {
            return Mono.just(new ApiKeyLookup(null, ConfigurationStatus.NOT_CONFIGURED));
        }
        return client.fetch(Secret.class, secretName)
                .map(secret -> {
                    var value = readSecretValue(secret);
                    if (!StringUtils.hasText(value)) {
                        return new ApiKeyLookup(null, ConfigurationStatus.SECRET_INVALID);
                    }
                    return new ApiKeyLookup(value, ConfigurationStatus.READY);
                })
                .defaultIfEmpty(new ApiKeyLookup(null, ConfigurationStatus.SECRET_MISSING))
                .onErrorResume(error -> {
                    log.warn("Failed to read secret referenced by TinyImage setting: {}", secretName);
                    return Mono.just(new ApiKeyLookup(null, ConfigurationStatus.SECRET_READ_FAILED));
                });
    }

    private static String readSecretValue(Secret secret) {
        Map<String, String> stringData = secret.getStringData();
        if (stringData != null) {
            var value = stringData.get(API_KEY_FIELD);
            if (StringUtils.hasText(value)) {
                return value.trim();
            }
        }
        Map<String, byte[]> data = secret.getData();
        if (data == null) {
            return null;
        }
        byte[] bytes = data.get(API_KEY_FIELD);
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        var value = new String(bytes, StandardCharsets.UTF_8).trim();
        return StringUtils.hasText(value) ? value : null;
    }

    private TinyImageSettings normalize(TinyImageSettings settings) {
        if (settings == null) {
            return TinyImageSettings.failClosedDefaults();
        }
        if (!StringUtils.hasText(settings.getProvider())) {
            settings.setProvider("tinypng");
        } else {
            settings.setProvider(settings.getProvider().trim());
        }
        settings.setMaxConcurrency(Math.max(1, Math.min(settings.getMaxConcurrency(), 4)));
        return settings;
    }

    public static String messageFor(ConfigurationStatus status) {
        return switch (status) {
            case NOT_CONFIGURED -> "尚未配置 TinyPNG API Key";
            case SECRET_MISSING -> "API Key 所属 Secret 不存在";
            case SECRET_INVALID -> "Secret 中缺少有效的 apiKey 字段";
            case SECRET_READ_FAILED -> "无法读取 API Key 所属 Secret";
            case PROVIDER_UNAVAILABLE -> "当前配置的压缩平台不可用";
            case READY -> "";
        };
    }

    private record ApiKeyLookup(String value, ConfigurationStatus status) {}
}
