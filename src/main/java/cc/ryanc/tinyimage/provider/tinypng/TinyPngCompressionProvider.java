package cc.ryanc.tinyimage.provider.tinypng;

import cc.ryanc.tinyimage.config.ConfigurationStatus;
import cc.ryanc.tinyimage.config.SecretValueReader;
import cc.ryanc.tinyimage.config.TinyImageSettingsService;
import cc.ryanc.tinyimage.provider.CompressionErrorCodes;
import cc.ryanc.tinyimage.provider.CompressionException;
import cc.ryanc.tinyimage.provider.CompressionOptions;
import cc.ryanc.tinyimage.provider.CompressionProvider;
import cc.ryanc.tinyimage.provider.CompressionRequest;
import cc.ryanc.tinyimage.provider.CompressionResult;
import cc.ryanc.tinyimage.provider.ConnectionTestResult;
import cc.ryanc.tinyimage.provider.ProviderCapabilities;
import cc.ryanc.tinyimage.provider.ProviderHealth;
import cc.ryanc.tinyimage.provider.ProviderQuota;
import cc.ryanc.tinyimage.provider.ProviderQuotaTracker;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Mono;

@Component
@RequiredArgsConstructor
public class TinyPngCompressionProvider implements CompressionProvider {

    public static final String ID = "tinypng";

    public static final long MAX_INPUT_BYTES = 500L * 1024 * 1024;

    private static final Set<String> SUPPORTED_MEDIA_TYPES = Set.of("image/png", "image/jpeg", "image/webp");

    private static final ProviderCapabilities CAPABILITIES =
            new ProviderCapabilities(SUPPORTED_MEDIA_TYPES, MAX_INPUT_BYTES, true, true, true, true);

    private final TinyPngClient client;

    private final TinyImageSettingsService settingsService;

    private final SecretValueReader secretReader;

    private final ProviderQuotaTracker quotaTracker;

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String displayName() {
        return "TinyPNG";
    }

    @Override
    public String settingGroup() {
        return TinyPngSettings.SETTING_GROUP;
    }

    @Override
    public ProviderCapabilities capabilities() {
        return CAPABILITIES;
    }

    @Override
    public Mono<ProviderHealth> checkConfiguration() {
        return resolveTinyPngConfig()
                .flatMap(config -> secretReader
                        .read(config.getApiKeySecretName(), TinyPngSettings.API_KEY_FIELD)
                        .map(lookup -> toHealth(lookup.status())));
    }

    @Override
    public Mono<Integer> monthlyQuotaLimit() {
        return resolveTinyPngConfig().mapNotNull(TinyPngSettings::normalizedMonthlyQuotaLimit);
    }

    @Override
    public Mono<ConnectionTestResult> testConnection() {
        var currentMonth = YearMonth.now(ZoneOffset.UTC).toString();
        return resolveTinyPngConfig().flatMap(config -> {
            var quotaLimit = config.normalizedMonthlyQuotaLimit();
            return secretReader
                    .read(config.getApiKeySecretName(), TinyPngSettings.API_KEY_FIELD)
                    .flatMap(lookup -> {
                        if (!lookup.isReady()) {
                            var health = toHealth(lookup.status());
                            return Mono.just(new ConnectionTestResult(
                                    ID,
                                    displayName(),
                                    false,
                                    health.status().getCode(),
                                    health.message(),
                                    null,
                                    currentMonth,
                                    quotaLimit));
                        }
                        return client.validate(lookup.value()).map(validation -> {
                            if (validation.usageCount() != null) {
                                quotaTracker.record(ID, validation.usageCount(), currentMonth);
                            }
                            return new ConnectionTestResult(
                                    ID,
                                    displayName(),
                                    validation.valid(),
                                    validation.code(),
                                    validation.message(),
                                    validation.usageCount(),
                                    currentMonth,
                                    quotaLimit);
                        });
                    });
        });
    }

    @Override
    public Mono<CompressionResult> compress(CompressionRequest request) {
        if (request.originalSize() > MAX_INPUT_BYTES) {
            return Mono.error(new CompressionException(
                    CompressionErrorCodes.FILE_TOO_LARGE,
                    CompressionException.ErrorScope.ATTACHMENT,
                    "图片超过 TinyPNG 500MB 单文件限制"));
        }
        return resolveTinyPngConfig()
                .flatMap(config -> secretReader
                        .read(config.getApiKeySecretName(), TinyPngSettings.API_KEY_FIELD)
                        .flatMap(lookup -> {
                            if (!lookup.isReady()) {
                                var health = toHealth(lookup.status());
                                return Mono.error(new CompressionException(
                                        health.status().getCode(),
                                        CompressionException.ErrorScope.JOB,
                                        health.message()));
                            }
                            return executeCompression(request, lookup.value(), config.normalizedMonthlyQuotaLimit());
                        }))
                .onErrorMap(
                        error -> !(error instanceof CompressionException),
                        error -> new CompressionException(
                                CompressionErrorCodes.UNKNOWN,
                                CompressionException.ErrorScope.JOB,
                                "TinyPNG 压缩失败",
                                error));
    }

    private Mono<CompressionResult> executeCompression(
            CompressionRequest request, String apiKey, @Nullable Integer quotaLimit) {
        var requestType = CompressionProvider.normalizeMediaType(request.mediaType());
        return client.upload(request.sourceFile(), requestType, apiKey).flatMap(upload -> {
            var outputType = CompressionProvider.normalizeMediaType(upload.outputType());
            if (!requestType.equals(outputType)) {
                return Mono.error(new CompressionException(
                        CompressionErrorCodes.FORMAT_CHANGED,
                        CompressionException.ErrorScope.ATTACHMENT,
                        "压缩结果格式与原图不一致"));
            }
            var usageMonth = YearMonth.now(ZoneOffset.UTC).toString();
            if (upload.usageCount() != null) {
                quotaTracker.record(ID, upload.usageCount(), usageMonth);
            }
            var options = request.options() == null ? CompressionOptions.defaults() : request.options();
            var resizeSpec = buildResizeSpec(options, upload.outputWidth(), upload.outputHeight());
            var preserveFields = buildPreserveFields(options, requestType);
            boolean needsTransform = resizeSpec != null || !preserveFields.isEmpty();

            if (!needsTransform && (upload.outputSize() <= 0 || upload.outputSize() >= request.originalSize())) {
                return Mono.just(new CompressionResult(
                        ID,
                        null,
                        outputType,
                        request.originalSize(),
                        upload.outputSize(),
                        upload.outputWidth(),
                        upload.outputHeight(),
                        upload.outputWidth(),
                        upload.outputHeight(),
                        new ProviderQuota(upload.usageCount(), usageMonth, quotaLimit),
                        false));
            }

            if (needsTransform) {
                return client.transformAndDownload(upload.location(), apiKey, resizeSpec, preserveFields)
                        .map(transformed -> {
                            var finalUsage =
                                    transformed.usageCount() != null ? transformed.usageCount() : upload.usageCount();
                            if (finalUsage != null) {
                                quotaTracker.record(ID, finalUsage, usageMonth);
                            }
                            var finalWidth = transformed.width() != null ? transformed.width() : upload.outputWidth();
                            var finalHeight =
                                    transformed.height() != null ? transformed.height() : upload.outputHeight();
                            boolean resized = resizeSpec != null
                                    && (finalWidth < upload.outputWidth() || finalHeight < upload.outputHeight());
                            return new CompressionResult(
                                    ID,
                                    transformed.file(),
                                    outputType,
                                    request.originalSize(),
                                    transformed.outputSize(),
                                    upload.outputWidth(),
                                    upload.outputHeight(),
                                    finalWidth,
                                    finalHeight,
                                    new ProviderQuota(finalUsage, usageMonth, quotaLimit),
                                    resized);
                        });
            }

            return client.download(upload.location(), apiKey, upload.outputSize())
                    .map(compressedFile -> new CompressionResult(
                            ID,
                            compressedFile,
                            outputType,
                            request.originalSize(),
                            upload.outputSize(),
                            upload.outputWidth(),
                            upload.outputHeight(),
                            upload.outputWidth(),
                            upload.outputHeight(),
                            new ProviderQuota(upload.usageCount(), usageMonth, quotaLimit),
                            false));
        });
    }

    private Mono<TinyPngSettings> resolveTinyPngConfig() {
        return settingsService
                .getGroupSettings(TinyPngSettings.SETTING_GROUP, TinyPngSettings.class, new TinyPngSettings())
                .flatMap(config -> {
                    if (StringUtils.hasText(config.getApiKeySecretName())) {
                        return Mono.just(config);
                    }
                    // Fallback to legacy basic.apiKeySecretName for seamless upgrade.
                    return settingsService.getSettings().map(basic -> {
                        if (StringUtils.hasText(basic.getApiKeySecretName())) {
                            config.setApiKeySecretName(basic.getApiKeySecretName());
                        }
                        return config;
                    });
                });
    }

    static TinyPngClient.@Nullable ResizeSpec buildResizeSpec(
            CompressionOptions options, int originalWidth, int originalHeight) {
        if (!options.hasResizeBounds() || originalWidth <= 0 || originalHeight <= 0) {
            return null;
        }
        Integer maxWidth = options.maxWidth();
        Integer maxHeight = options.maxHeight();
        boolean exceedsWidth = maxWidth != null && originalWidth > maxWidth;
        boolean exceedsHeight = maxHeight != null && originalHeight > maxHeight;
        if (!exceedsWidth && !exceedsHeight) {
            return null;
        }
        if (maxWidth != null && maxHeight != null) {
            return new TinyPngClient.ResizeSpec("fit", maxWidth, maxHeight);
        }
        if (maxWidth != null) {
            return new TinyPngClient.ResizeSpec("scale", maxWidth, null);
        }
        return new TinyPngClient.ResizeSpec("scale", null, maxHeight);
    }

    static List<String> buildPreserveFields(CompressionOptions options, String normalizedMediaType) {
        if (!options.hasPreserveMetadata()) {
            return List.of();
        }
        return options.preserveMetadata().stream()
                .filter(field -> !"location".equals(field) || !"image/png".equals(normalizedMediaType))
                .sorted()
                .toList();
    }

    private static ProviderHealth toHealth(ConfigurationStatus status) {
        return switch (status) {
            case READY -> ProviderHealth.ready();
            case NOT_CONFIGURED -> ProviderHealth.of(status, "尚未在 TinyPNG 选项卡中配置 API Key");
            case SECRET_MISSING -> ProviderHealth.of(status, "TinyPNG API Key 所属 Secret 不存在");
            case SECRET_INVALID -> ProviderHealth.of(status, "Secret 中缺少有效的 apiKey 字段");
            case SECRET_READ_FAILED -> ProviderHealth.of(status, "无法读取 TinyPNG API Key 所属 Secret");
            default -> ProviderHealth.of(status);
        };
    }
}
