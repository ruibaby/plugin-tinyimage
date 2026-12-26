package cc.ryanc.tinyimage.config;

import cc.ryanc.tinyimage.provider.CompressionProvider;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Mono;
import run.halo.app.plugin.ReactiveSettingFetcher;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

@Slf4j
@Service
@RequiredArgsConstructor
public class TinyImageSettingsService {

    public static final String SETTING_GROUP = "basic";

    private static final Set<String> VALID_PRESERVE_FIELDS = Set.of("copyright", "creation", "location");

    private static final JsonMapper JSON_MAPPER = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    private final ReactiveSettingFetcher settingFetcher;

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

    public <T> Mono<T> getProviderSettings(String providerId, Class<T> type, T defaultValue) {
        if (!StringUtils.hasText(providerId)) {
            return Mono.just(defaultValue);
        }
        return settingFetcher
                .getSettingValue(SETTING_GROUP)
                .mapNotNull(root -> {
                    var section = root.path(providerId);
                    if (section.isMissingNode() || section.isNull() || !section.isObject()) {
                        return null;
                    }
                    return JSON_MAPPER.treeToValue(section, type);
                })
                .defaultIfEmpty(defaultValue)
                .onErrorResume(error -> {
                    log.warn("Failed to read TinyImage provider settings for {}; using defaults", providerId);
                    return Mono.just(defaultValue);
                });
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
        settings.setBackupRetentionDays(Math.max(0, Math.min(settings.getBackupRetentionDays(), 3650)));
        settings.setMinFileSizeKb(Math.max(0L, settings.getMinFileSizeKb()));
        if (settings.getExcludedPolicyNames() == null) {
            settings.setExcludedPolicyNames(List.of());
        } else {
            settings.setExcludedPolicyNames(settings.getExcludedPolicyNames().stream()
                    .filter(StringUtils::hasText)
                    .map(String::trim)
                    .distinct()
                    .toList());
        }
        if (settings.getExcludedGroupNames() == null) {
            settings.setExcludedGroupNames(List.of());
        } else {
            settings.setExcludedGroupNames(settings.getExcludedGroupNames().stream()
                    .filter(StringUtils::hasText)
                    .map(String::trim)
                    .distinct()
                    .toList());
        }
        if (settings.getEnabledMediaTypes() == null) {
            settings.setEnabledMediaTypes(TinyImageSettings.DEFAULT_MEDIA_TYPES);
        } else {
            var normalizedTypes = settings.getEnabledMediaTypes().stream()
                    .map(CompressionProvider::normalizeMediaType)
                    .filter(StringUtils::hasText)
                    .distinct()
                    .toList();
            settings.setEnabledMediaTypes(normalizedTypes);
        }
        if (settings.getMaxWidth() != null && settings.getMaxWidth() <= 0) {
            settings.setMaxWidth(null);
        }
        if (settings.getMaxHeight() != null && settings.getMaxHeight() <= 0) {
            settings.setMaxHeight(null);
        }
        if (settings.getPreserveMetadata() == null) {
            settings.setPreserveMetadata(TinyImageSettings.DEFAULT_PRESERVE_METADATA);
        } else {
            var normalizedPreserve = settings.getPreserveMetadata().stream()
                    .filter(StringUtils::hasText)
                    .map(value -> value.trim().toLowerCase(Locale.ROOT))
                    .filter(VALID_PRESERVE_FIELDS::contains)
                    .distinct()
                    .toList();
            settings.setPreserveMetadata(normalizedPreserve);
        }
        return settings;
    }

    public static String defaultMessageFor(ConfigurationStatus status) {
        return switch (status) {
            case NOT_CONFIGURED -> "尚未完成压缩平台配置";
            case SECRET_MISSING -> "引用的密钥不存在，请重新选择";
            case SECRET_INVALID -> "密钥中缺少必需的凭据字段";
            case SECRET_READ_FAILED -> "无法读取压缩平台密钥";
            case INVALID_CONFIG -> "压缩平台配置无效";
            case PROVIDER_UNAVAILABLE -> "当前选择的压缩平台不可用";
            case READY -> "";
        };
    }
}
