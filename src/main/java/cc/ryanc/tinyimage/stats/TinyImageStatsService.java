package cc.ryanc.tinyimage.stats;

import cc.ryanc.tinyimage.config.ConfigurationStatus;
import cc.ryanc.tinyimage.config.TinyImageSettingsService;
import cc.ryanc.tinyimage.core.CompressionRecordStore;
import cc.ryanc.tinyimage.extension.CompressionRecord;
import cc.ryanc.tinyimage.provider.CompressionProvider;
import cc.ryanc.tinyimage.provider.CompressionProviderRegistry;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

@Service
@RequiredArgsConstructor
public class TinyImageStatsService {

    private static final int DEFAULT_RECORD_LIMIT = 20;

    private static final int MAX_RECORD_LIMIT = 100;

    private final TinyImageSettingsService settingsService;

    private final CompressionProviderRegistry providerRegistry;

    private final CompressionRecordStore recordStore;

    public Mono<TinyImageStats> getStats(Integer requestedLimit) {
        int limit =
                requestedLimit == null ? DEFAULT_RECORD_LIMIT : Math.max(1, Math.min(requestedLimit, MAX_RECORD_LIMIT));
        return settingsService.getSettings().flatMap(settings -> {
            var provider = providerRegistry.find(settings.getProvider()).orElse(null);
            var statusMono = provider == null
                    ? Mono.just(ConfigurationStatus.PROVIDER_UNAVAILABLE)
                    : settingsService.checkSecretConfiguration(settings);
            return statusMono
                    .zipWith(recordStore.listAll().collectList())
                    .map(tuple -> buildStats(settings, provider, tuple.getT1(), tuple.getT2(), limit));
        });
    }

    private TinyImageStats buildStats(
            cc.ryanc.tinyimage.config.TinyImageSettings settings,
            CompressionProvider provider,
            ConfigurationStatus status,
            List<CompressionRecord> records,
            int limit) {
        long compressedCount = 0;
        long skippedCount = 0;
        long failedCount = 0;
        long processingCount = 0;
        long savedBytes = 0;
        long compressedOriginalBytes = 0;
        var currentMonth = YearMonth.now(ZoneOffset.UTC).toString();
        long monthUsageCount = 0;
        var providerId = provider == null ? settings.getProvider() : provider.id();

        for (var record : records) {
            var spec = record.getSpec();
            if (spec == null || spec.getStatus() == null) {
                continue;
            }
            switch (spec.getStatus()) {
                case COMPRESSED -> {
                    compressedCount++;
                    savedBytes += nonNull(spec.getSavedBytes());
                    compressedOriginalBytes += nonNull(spec.getOriginalSize());
                }
                case SKIPPED -> skippedCount++;
                case FAILED -> failedCount++;
                case QUEUED, RUNNING -> processingCount++;
            }
            if (providerId.equals(spec.getProvider())
                    && currentMonth.equals(spec.getUsageMonth())
                    && spec.getUsageCount() != null) {
                monthUsageCount = Math.max(monthUsageCount, spec.getUsageCount());
            }
        }

        var averageSavedPercent =
                compressedOriginalBytes > 0 ? roundPercent(savedBytes * 100.0 / compressedOriginalBytes) : 0.0;
        var views = records.stream()
                .map(this::toView)
                .sorted(Comparator.comparing(
                                CompressionRecordView::finishedAt, Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(
                                CompressionRecordView::queuedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(limit)
                .toList();
        var providerName = provider == null ? settings.getProvider() : provider.displayName();
        var supportedMediaTypes = provider == null
                ? List.<String>of()
                : provider.supportedMediaTypes().stream().sorted().toList();
        var ready = provider != null && status.isReady();
        var configurationCode =
                provider == null ? ConfigurationStatus.PROVIDER_UNAVAILABLE.getCode() : status.getCode();
        return new TinyImageStats(
                providerId,
                providerName,
                ready,
                configurationCode,
                settings.isAutoCompress(),
                settings.getMaxConcurrency(),
                supportedMediaTypes,
                records.size(),
                compressedCount,
                skippedCount,
                failedCount,
                processingCount,
                savedBytes,
                compressedOriginalBytes,
                averageSavedPercent,
                monthUsageCount,
                currentMonth,
                Instant.now(),
                views);
    }

    private CompressionRecordView toView(CompressionRecord record) {
        var spec = record.getSpec();
        if (spec == null) {
            spec = new CompressionRecord.CompressionRecordSpec();
        }
        long originalSize = nonNull(spec.getOriginalSize());
        long compressedSize = nonNull(spec.getCompressedSize());
        long savedBytes = nonNull(spec.getSavedBytes());
        var savedPercent = originalSize > 0 ? roundPercent(savedBytes * 100.0 / originalSize) : 0.0;
        return new CompressionRecordView(
                record.getMetadata() == null ? null : record.getMetadata().getName(),
                spec.getAttachmentName(),
                spec.getDisplayName(),
                spec.getMediaType(),
                spec.getProvider(),
                spec.getStatus() == null ? "" : spec.getStatus().name().toLowerCase(Locale.ROOT),
                originalSize,
                compressedSize,
                savedBytes,
                savedPercent,
                spec.getOriginalWidth(),
                spec.getOriginalHeight(),
                spec.getCompressedWidth(),
                spec.getCompressedHeight(),
                spec.getUsageCount(),
                spec.getUsageMonth(),
                spec.getErrorCode(),
                spec.getErrorMessage(),
                spec.getQueuedAt(),
                spec.getStartedAt(),
                spec.getFinishedAt(),
                spec.getDurationMs());
    }

    private static long nonNull(Long value) {
        return value == null ? 0L : value;
    }

    private static double roundPercent(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
