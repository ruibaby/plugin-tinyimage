package cc.ryanc.tinyimage.stats;

import cc.ryanc.tinyimage.config.ConfigurationStatus;
import cc.ryanc.tinyimage.config.TinyImageSettings;
import cc.ryanc.tinyimage.core.CompressionJobService;
import cc.ryanc.tinyimage.core.CompressionRecordStore;
import cc.ryanc.tinyimage.extension.CompressionRecord;
import cc.ryanc.tinyimage.extension.CompressionStatus;
import cc.ryanc.tinyimage.provider.CompressionProvider;
import cc.ryanc.tinyimage.provider.ProviderHealth;
import cc.ryanc.tinyimage.provider.ProviderQuotaTracker;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.attachment.Attachment;
import run.halo.app.extension.ListResult;
import run.halo.app.extension.ReactiveExtensionClient;

@Service
public class TinyImageStatsService {

    private static final int DEFAULT_PAGE_SIZE = 20;

    private static final int MAX_PAGE_SIZE = 100;

    private final CompressionJobService jobService;

    private final CompressionRecordStore recordStore;

    private final ProviderQuotaTracker quotaTracker;

    @Nullable
    private final ReactiveExtensionClient client;

    private final Object indexLock = new Object();

    private final Map<String, RecordSummary> recordIndex = new HashMap<>();

    private final Map<String, Optional<RecordSummary>> pendingMutations = new LinkedHashMap<>();

    private boolean indexLoaded = false;

    private boolean indexLoading = false;

    private long indexSeq = 0;

    private long syncedStoreVersion = -1;

    @Nullable
    private Mono<Void> inFlightLoad;

    @Nullable
    private CachedAggregate aggregateCache;

    @Autowired
    public TinyImageStatsService(
            CompressionJobService jobService,
            CompressionRecordStore recordStore,
            ProviderQuotaTracker quotaTracker,
            @Nullable ReactiveExtensionClient client) {
        this.jobService = jobService;
        this.recordStore = recordStore;
        this.quotaTracker = quotaTracker;
        this.client = client;
        this.recordStore.addRecordChangeListener(new CompressionRecordStore.RecordChangeListener() {
            @Override
            public void onRecordSaved(CompressionRecord record) {
                if (record.getMetadata() == null) {
                    return;
                }
                var name = record.getMetadata().getName();
                if (!StringUtils.hasText(name)) {
                    return;
                }
                var summary = RecordSummary.from(record);
                synchronized (indexLock) {
                    if (indexLoaded) {
                        recordIndex.put(name, summary);
                        indexSeq++;
                        syncedStoreVersion = Math.max(syncedStoreVersion, recordStore.mutationVersion());
                    } else if (indexLoading) {
                        pendingMutations.put(name, Optional.of(summary));
                    }
                }
            }

            @Override
            public void onRecordDeleted(String recordName) {
                if (!StringUtils.hasText(recordName)) {
                    return;
                }
                synchronized (indexLock) {
                    if (indexLoaded) {
                        recordIndex.remove(recordName);
                        indexSeq++;
                        syncedStoreVersion = Math.max(syncedStoreVersion, recordStore.mutationVersion());
                    } else if (indexLoading) {
                        pendingMutations.put(recordName, Optional.empty());
                    }
                }
            }
        });
    }

    TinyImageStatsService(
            CompressionJobService jobService, CompressionRecordStore recordStore, ProviderQuotaTracker quotaTracker) {
        this(jobService, recordStore, quotaTracker, null);
    }

    public Mono<TinyImageStats> getStats() {
        return jobService.resolveConfiguration().flatMap(resolution -> {
            var settings = resolution.settings();
            var provider = resolution.provider();
            var providerId = provider == null ? settings.getProvider() : provider.id();
            var currentMonth = YearMonth.now(ZoneOffset.UTC).toString();
            var quotaLimitMono = provider == null
                    ? Mono.just(Optional.<Integer>empty())
                    : provider.monthlyQuotaLimit().map(Optional::of).defaultIfEmpty(Optional.empty());
            var coverageMono = jobService.computeLibraryCoverage(settings, provider);
            var aggregateMono = loadAggregate(providerId, currentMonth);
            return Mono.zip(quotaLimitMono, coverageMono, aggregateMono)
                    .map(tuple -> buildStats(
                            settings,
                            provider,
                            resolution.health(),
                            tuple.getT1().orElse(null),
                            tuple.getT2(),
                            tuple.getT3(),
                            providerId,
                            currentMonth));
        });
    }

    public Mono<ListResult<CompressionRecordView>> listRecords(
            @Nullable String status,
            @Nullable String provider,
            @Nullable String keyword,
            @Nullable Integer page,
            @Nullable Integer size) {
        int safePage = page == null ? 1 : Math.max(1, page);
        int safeSize = size == null ? DEFAULT_PAGE_SIZE : Math.max(1, Math.min(size, MAX_PAGE_SIZE));
        return recordStore
                .listPage(status, provider, keyword, safePage, safeSize)
                .flatMap(result -> toViewsWithPermalinks(result.getItems())
                        .map(views -> new ListResult<>(result.getPage(), result.getSize(), result.getTotal(), views)));
    }

    public Mono<ListResult<CompressionRecordView>> listTrash(
            @Nullable String keyword, @Nullable Integer page, @Nullable Integer size) {
        int safePage = page == null ? 1 : Math.max(1, page);
        int safeSize = size == null ? DEFAULT_PAGE_SIZE : Math.max(1, Math.min(size, MAX_PAGE_SIZE));
        return recordStore
                .listBackupPage(keyword, safePage, safeSize)
                .flatMap(result -> toViewsWithPermalinks(result.getItems())
                        .map(views -> new ListResult<>(result.getPage(), result.getSize(), result.getTotal(), views)));
    }

    private Mono<RecordAggregate> loadAggregate(String providerId, String currentMonth) {
        Mono<Void> loadMono;
        synchronized (indexLock) {
            long storeVersion = recordStore.mutationVersion();
            if (indexLoaded && syncedStoreVersion == storeVersion) {
                return Mono.just(computeOrGetCachedAggregateLocked(providerId, currentMonth));
            }
            if (inFlightLoad == null) {
                indexLoaded = false;
                indexLoading = true;
                pendingMutations.clear();
                inFlightLoad = recordStore
                        .listAll()
                        .collectList()
                        .doOnNext(records -> {
                            synchronized (indexLock) {
                                recordIndex.clear();
                                for (var record : records) {
                                    var name = record.getMetadata() == null
                                            ? null
                                            : record.getMetadata().getName();
                                    if (StringUtils.hasText(name)) {
                                        recordIndex.put(name, RecordSummary.from(record));
                                    }
                                }
                                for (var entry : pendingMutations.entrySet()) {
                                    if (entry.getValue().isPresent()) {
                                        recordIndex.put(
                                                entry.getKey(), entry.getValue().get());
                                    } else {
                                        recordIndex.remove(entry.getKey());
                                    }
                                }
                                pendingMutations.clear();
                                indexLoading = false;
                                indexLoaded = true;
                                syncedStoreVersion = recordStore.mutationVersion();
                                indexSeq++;
                                aggregateCache = null;
                                inFlightLoad = null;
                            }
                        })
                        .doOnError(ignored -> resetLoadStateLocked())
                        .then()
                        .cache();
            }
            loadMono = inFlightLoad;
        }
        return loadMono.then(Mono.fromSupplier(() -> {
            synchronized (indexLock) {
                return computeOrGetCachedAggregateLocked(providerId, currentMonth);
            }
        }));
    }

    private void resetLoadStateLocked() {
        synchronized (indexLock) {
            indexLoading = false;
            pendingMutations.clear();
            inFlightLoad = null;
        }
    }

    private RecordAggregate computeOrGetCachedAggregateLocked(String providerId, String currentMonth) {
        if (aggregateCache != null
                && aggregateCache.indexSeq() == indexSeq
                && aggregateCache.providerId().equals(providerId)
                && aggregateCache.usageMonth().equals(currentMonth)) {
            return aggregateCache.aggregate();
        }
        var aggregate = aggregateSummaries(recordIndex.values(), providerId, currentMonth);
        aggregateCache = new CachedAggregate(indexSeq, providerId, currentMonth, aggregate);
        return aggregate;
    }

    private RecordAggregate aggregateSummaries(
            Collection<RecordSummary> summaries, String providerId, String currentMonth) {
        long compressedCount = 0;
        long skippedCount = 0;
        long failedCount = 0;
        long restoredCount = 0;
        long queuedCount = 0;
        long runningCount = 0;
        long backupCount = 0;
        long backupTotalBytes = 0;
        long savedBytes = 0;
        long compressedOriginalBytes = 0;

        Instant latestUsageTimestamp = null;
        Integer latestRecordUsageCount = null;

        for (var summary : summaries) {
            if (summary.status() == null) {
                continue;
            }
            if (summary.hasBackup()) {
                backupCount++;
                backupTotalBytes += summary.backupSize();
            }
            switch (summary.status()) {
                case COMPRESSED -> {
                    compressedCount++;
                    savedBytes += summary.savedBytes();
                    compressedOriginalBytes += summary.originalSize();
                }
                case SKIPPED -> skippedCount++;
                case FAILED -> failedCount++;
                case RESTORED -> restoredCount++;
                case QUEUED -> queuedCount++;
                case RUNNING -> runningCount++;
            }
            if (providerId.equals(summary.provider())
                    && currentMonth.equals(summary.usageMonth())
                    && summary.usageCount() != null) {
                Instant timestamp = summary.sortTime();
                if (latestRecordUsageCount == null
                        || (timestamp != null
                                && (latestUsageTimestamp == null || timestamp.isAfter(latestUsageTimestamp)))) {
                    latestUsageTimestamp = timestamp;
                    latestRecordUsageCount = summary.usageCount();
                }
            }
        }

        long processingCount = queuedCount + runningCount;
        long totalOperations = compressedCount + skippedCount + failedCount + restoredCount + processingCount;
        var averageSavedPercent =
                compressedOriginalBytes > 0 ? roundPercent(savedBytes * 100.0 / compressedOriginalBytes) : 0.0;

        return new RecordAggregate(
                totalOperations,
                compressedCount,
                skippedCount,
                failedCount,
                restoredCount,
                processingCount,
                queuedCount,
                runningCount,
                backupCount,
                backupTotalBytes,
                savedBytes,
                compressedOriginalBytes,
                averageSavedPercent,
                latestRecordUsageCount,
                latestUsageTimestamp);
    }

    private TinyImageStats buildStats(
            TinyImageSettings settings,
            @Nullable CompressionProvider provider,
            ProviderHealth health,
            @Nullable Integer monthlyQuotaLimit,
            CompressionJobService.LibraryCoverage coverage,
            RecordAggregate aggregate,
            String providerId,
            String currentMonth) {
        long monthUsageCount = resolveMonthUsageCount(
                providerId, currentMonth, aggregate.latestRecordUsageCount(), aggregate.latestUsageTimestamp());

        var providerName = provider == null ? settings.getProvider() : provider.displayName();
        var supportedMediaTypes = provider == null
                ? List.<String>of()
                : provider.supportedMediaTypes().stream().sorted().toList();
        var ready = provider != null && health.isReady();
        var configurationCode = provider == null
                ? ConfigurationStatus.PROVIDER_UNAVAILABLE.getCode()
                : health.status().getCode();
        var haltState = jobService.currentHaltState();

        return new TinyImageStats(
                providerId,
                providerName,
                ready,
                configurationCode,
                health.message(),
                provider == null ? null : provider.capabilities(),
                settings.isAutoCompress(),
                settings.isBackupOriginal(),
                settings.getBackupRetentionDays(),
                settings.getMaxConcurrency(),
                settings.getMinFileSizeKb(),
                settings.getEnabledMediaTypes() == null ? List.of() : settings.getEnabledMediaTypes(),
                settings.getExcludedPolicyNames() == null ? List.of() : settings.getExcludedPolicyNames(),
                settings.getExcludedGroupNames() == null ? List.of() : settings.getExcludedGroupNames(),
                settings.isResizeEnabled(),
                settings.getMaxWidth(),
                settings.getMaxHeight(),
                settings.getPreserveMetadata() == null ? List.of() : settings.getPreserveMetadata(),
                supportedMediaTypes,
                aggregate.totalOperations(),
                aggregate.compressedCount(),
                aggregate.skippedCount(),
                aggregate.failedCount(),
                aggregate.restoredCount(),
                aggregate.processingCount(),
                aggregate.queuedCount(),
                aggregate.runningCount(),
                aggregate.backupCount(),
                aggregate.backupTotalBytes(),
                coverage.eligibleCount(),
                coverage.optimizedCount(),
                coverage.unprocessedCount(),
                aggregate.savedBytes(),
                aggregate.compressedOriginalBytes(),
                aggregate.averageSavedPercent(),
                monthUsageCount,
                monthlyQuotaLimit,
                currentMonth,
                haltState == null ? null : haltState.code(),
                haltState == null ? null : haltState.message(),
                Instant.now());
    }

    private long resolveMonthUsageCount(
            String providerId,
            String currentMonth,
            @Nullable Integer latestRecordUsageCount,
            @Nullable Instant latestRecordTimestamp) {
        var observed = quotaTracker.latestForMonth(providerId, currentMonth);
        if (observed.isPresent()) {
            if (latestRecordTimestamp == null
                    || !latestRecordTimestamp.isAfter(observed.get().observedAt())) {
                return observed.get().usageCount();
            }
        }
        return latestRecordUsageCount == null ? 0L : latestRecordUsageCount;
    }

    private Mono<List<CompressionRecordView>> toViewsWithPermalinks(List<CompressionRecord> records) {
        if (records.isEmpty()) {
            return Mono.just(List.of());
        }
        if (client == null) {
            return Mono.just(
                    records.stream().map(record -> toView(record, null)).toList());
        }
        return Flux.fromIterable(records)
                .flatMapSequential(
                        record -> {
                            var spec = record.getSpec();
                            var storedPermalink = spec == null ? null : spec.getPermalink();
                            var attachmentName = spec == null ? null : spec.getAttachmentName();
                            if (StringUtils.hasText(storedPermalink) || !StringUtils.hasText(attachmentName)) {
                                return Mono.just(toView(record, storedPermalink));
                            }
                            return client.fetch(Attachment.class, attachmentName)
                                    .map(att -> att.getStatus() == null
                                            ? ""
                                            : Optional.ofNullable(
                                                            att.getStatus().getPermalink())
                                                    .orElse(""))
                                    .onErrorReturn("")
                                    .defaultIfEmpty("")
                                    .map(resolved -> toView(record, StringUtils.hasText(resolved) ? resolved : null));
                        },
                        8)
                .collectList();
    }

    CompressionRecordView toView(CompressionRecord record) {
        var spec = record.getSpec();
        return toView(record, spec == null ? null : spec.getPermalink());
    }

    private CompressionRecordView toView(CompressionRecord record, @Nullable String resolvedPermalink) {
        var spec = record.getSpec();
        if (spec == null) {
            spec = new CompressionRecord.CompressionRecordSpec();
        }
        long originalSize = nonNull(spec.getOriginalSize());
        long compressedSize = nonNull(spec.getCompressedSize());
        long savedBytes = nonNull(spec.getSavedBytes());
        var savedPercent = originalSize > 0 ? roundPercent(savedBytes * 100.0 / originalSize) : 0.0;
        var permalink = StringUtils.hasText(resolvedPermalink) ? resolvedPermalink : spec.getPermalink();
        return new CompressionRecordView(
                record.getMetadata() == null ? null : record.getMetadata().getName(),
                spec.getAttachmentName(),
                spec.getDisplayName(),
                permalink,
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
                Boolean.TRUE.equals(spec.getResized()),
                spec.getUsageCount(),
                spec.getUsageMonth(),
                spec.getErrorCode(),
                spec.getErrorMessage(),
                spec.getQueuedAt(),
                spec.getStartedAt(),
                spec.getFinishedAt(),
                spec.getDurationMs(),
                StringUtils.hasText(spec.getBackupFileName()),
                spec.getBackupSize(),
                spec.getBackupCreatedAt(),
                spec.getRestoredAt());
    }

    private static long nonNull(@Nullable Long value) {
        return value == null ? 0L : value;
    }

    private static double roundPercent(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private record RecordSummary(
            @Nullable CompressionStatus status,
            @Nullable String provider,
            long originalSize,
            long savedBytes,
            boolean hasBackup,
            long backupSize,
            @Nullable Integer usageCount,
            @Nullable String usageMonth,
            @Nullable Instant sortTime) {

        static RecordSummary from(CompressionRecord record) {
            var spec = record.getSpec();
            if (spec == null) {
                return new RecordSummary(null, null, 0L, 0L, false, 0L, null, null, record.resolveSortTime());
            }
            boolean hasBackup = StringUtils.hasText(spec.getBackupFileName());
            return new RecordSummary(
                    spec.getStatus(),
                    spec.getProvider(),
                    nonNull(spec.getOriginalSize()),
                    nonNull(spec.getSavedBytes()),
                    hasBackup,
                    hasBackup ? nonNull(spec.getBackupSize()) : 0L,
                    spec.getUsageCount(),
                    spec.getUsageMonth(),
                    record.resolveSortTime());
        }
    }

    private record RecordAggregate(
            long totalOperations,
            long compressedCount,
            long skippedCount,
            long failedCount,
            long restoredCount,
            long processingCount,
            long queuedCount,
            long runningCount,
            long backupCount,
            long backupTotalBytes,
            long savedBytes,
            long compressedOriginalBytes,
            double averageSavedPercent,
            @Nullable Integer latestRecordUsageCount,
            @Nullable Instant latestUsageTimestamp) {}

    private record CachedAggregate(long indexSeq, String providerId, String usageMonth, RecordAggregate aggregate) {}
}
