package cc.ryanc.tinyimage.stats;

import cc.ryanc.tinyimage.config.ConfigurationStatus;
import cc.ryanc.tinyimage.config.TinyImageSettings;
import cc.ryanc.tinyimage.core.CompressionJobService;
import cc.ryanc.tinyimage.core.CompressionRecordStore;
import cc.ryanc.tinyimage.extension.CompressionRecord;
import cc.ryanc.tinyimage.provider.CompressionProvider;
import cc.ryanc.tinyimage.provider.CompressionProviderRegistry;
import cc.ryanc.tinyimage.provider.ProviderHealth;
import cc.ryanc.tinyimage.provider.ProviderQuotaTracker;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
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

    private static final int DEFAULT_RECORD_LIMIT = 20;

    private static final int MAX_RECORD_LIMIT = 100;

    private static final int DEFAULT_PAGE_SIZE = 20;

    private static final int MAX_PAGE_SIZE = 100;

    private final CompressionJobService jobService;

    private final CompressionProviderRegistry providerRegistry;

    private final CompressionRecordStore recordStore;

    private final ProviderQuotaTracker quotaTracker;

    @Nullable
    private final ReactiveExtensionClient client;

    private final ConcurrentHashMap<String, CompressionRecord> recordIndex = new ConcurrentHashMap<>();

    private final AtomicBoolean indexLoaded = new AtomicBoolean(false);

    private final AtomicLong indexSeq = new AtomicLong(0);

    private final AtomicLong syncedStoreVersion = new AtomicLong(-1);

    private final AtomicReference<CachedAggregate> aggregateCache = new AtomicReference<>();

    private final Object indexLock = new Object();

    @Autowired
    public TinyImageStatsService(
            CompressionJobService jobService,
            CompressionProviderRegistry providerRegistry,
            CompressionRecordStore recordStore,
            ProviderQuotaTracker quotaTracker,
            @Nullable ReactiveExtensionClient client) {
        this.jobService = jobService;
        this.providerRegistry = providerRegistry;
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
                synchronized (indexLock) {
                    if (!indexLoaded.get()) {
                        return;
                    }
                    recordIndex.put(name, record);
                    indexSeq.incrementAndGet();
                    syncedStoreVersion.accumulateAndGet(recordStore.mutationVersion(), Math::max);
                }
            }

            @Override
            public void onRecordDeleted(String recordName) {
                if (!StringUtils.hasText(recordName)) {
                    return;
                }
                synchronized (indexLock) {
                    if (!indexLoaded.get()) {
                        return;
                    }
                    recordIndex.remove(recordName);
                    indexSeq.incrementAndGet();
                    syncedStoreVersion.accumulateAndGet(recordStore.mutationVersion(), Math::max);
                }
            }
        });
    }

    TinyImageStatsService(
            CompressionJobService jobService,
            CompressionProviderRegistry providerRegistry,
            CompressionRecordStore recordStore,
            ProviderQuotaTracker quotaTracker) {
        this(jobService, providerRegistry, recordStore, quotaTracker, null);
    }

    public Mono<TinyImageStats> getStats(@Nullable Integer requestedLimit) {
        int limit =
                requestedLimit == null ? DEFAULT_RECORD_LIMIT : Math.max(0, Math.min(requestedLimit, MAX_RECORD_LIMIT));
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
            var recentRecordsMono = limit <= 0
                    ? Mono.just(List.<CompressionRecordView>of())
                    : recordStore
                            .listPage(null, null, null, 1, limit)
                            .flatMap(page -> toViewsWithPermalinks(page.getItems()))
                            .defaultIfEmpty(List.of());
            return Mono.zip(quotaLimitMono, coverageMono, aggregateMono, recentRecordsMono)
                    .map(tuple -> buildStats(
                            settings,
                            provider,
                            resolution.health(),
                            tuple.getT1().orElse(null),
                            tuple.getT2(),
                            tuple.getT3(),
                            tuple.getT4(),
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
        long storeVersion = recordStore.mutationVersion();
        boolean needsInitialLoad = !indexLoaded.get();
        boolean externalVersionChanged = !needsInitialLoad && syncedStoreVersion.get() != storeVersion;
        if (!needsInitialLoad && !externalVersionChanged) {
            long seq = indexSeq.get();
            var cached = aggregateCache.get();
            if (cached != null
                    && cached.indexSeq() == seq
                    && cached.providerId().equals(providerId)
                    && cached.usageMonth().equals(currentMonth)) {
                return Mono.just(cached.aggregate());
            }
            var aggregate = aggregateRecords(recordIndex.values(), providerId, currentMonth);
            aggregateCache.set(new CachedAggregate(seq, providerId, currentMonth, aggregate));
            return Mono.just(aggregate);
        }
        long versionBeforeLoad = storeVersion;
        return recordStore.listAll().collectList().map(records -> {
            synchronized (indexLock) {
                recordIndex.clear();
                for (var record : records) {
                    var name = record.getMetadata() == null
                            ? null
                            : record.getMetadata().getName();
                    if (StringUtils.hasText(name)) {
                        recordIndex.put(name, record);
                    }
                }
                long versionAfterLoad = recordStore.mutationVersion();
                if (versionAfterLoad == versionBeforeLoad) {
                    indexLoaded.set(true);
                    syncedStoreVersion.set(versionBeforeLoad);
                } else {
                    indexLoaded.set(false);
                    syncedStoreVersion.set(-1);
                }
                long seq = indexSeq.incrementAndGet();
                var aggregate = aggregateRecords(recordIndex.values(), providerId, currentMonth);
                aggregateCache.set(new CachedAggregate(seq, providerId, currentMonth, aggregate));
                return aggregate;
            }
        });
    }

    private RecordAggregate aggregateRecords(
            Collection<CompressionRecord> records, String providerId, String currentMonth) {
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
        var formatTotals = new LinkedHashMap<String, FormatAccumulator>();

        Instant latestUsageTimestamp = null;
        Integer latestRecordUsageCount = null;

        for (var record : records) {
            var spec = record.getSpec();
            if (spec == null || spec.getStatus() == null) {
                continue;
            }
            if (StringUtils.hasText(spec.getBackupFileName())) {
                backupCount++;
                backupTotalBytes += nonNull(spec.getBackupSize());
            }
            switch (spec.getStatus()) {
                case COMPRESSED -> {
                    compressedCount++;
                    long orig = nonNull(spec.getOriginalSize());
                    long saved = nonNull(spec.getSavedBytes());
                    savedBytes += saved;
                    compressedOriginalBytes += orig;
                    var normalizedType = CompressionProvider.normalizeMediaType(spec.getMediaType());
                    if (!normalizedType.isEmpty()) {
                        var acc = formatTotals.computeIfAbsent(normalizedType, ignored -> new FormatAccumulator());
                        acc.count++;
                        acc.originalBytes += orig;
                        acc.savedBytes += saved;
                    }
                }
                case SKIPPED -> skippedCount++;
                case FAILED -> failedCount++;
                case RESTORED -> restoredCount++;
                case QUEUED -> queuedCount++;
                case RUNNING -> runningCount++;
            }
            if (providerId.equals(spec.getProvider())
                    && currentMonth.equals(spec.getUsageMonth())
                    && spec.getUsageCount() != null) {
                Instant timestamp = record.resolveSortTime();
                if (latestRecordUsageCount == null
                        || (timestamp != null
                                && (latestUsageTimestamp == null || timestamp.isAfter(latestUsageTimestamp)))) {
                    latestUsageTimestamp = timestamp;
                    latestRecordUsageCount = spec.getUsageCount();
                }
            }
        }

        long processingCount = queuedCount + runningCount;
        long totalOperations = compressedCount + skippedCount + failedCount + restoredCount + processingCount;
        var averageSavedPercent =
                compressedOriginalBytes > 0 ? roundPercent(savedBytes * 100.0 / compressedOriginalBytes) : 0.0;
        var formatBreakdown = formatTotals.entrySet().stream()
                .map(entry -> {
                    var acc = entry.getValue();
                    double pct = acc.originalBytes > 0 ? roundPercent(acc.savedBytes * 100.0 / acc.originalBytes) : 0.0;
                    return new TinyImageStats.FormatBreakdown(
                            entry.getKey(), acc.count, acc.originalBytes, acc.savedBytes, pct);
                })
                .sorted(Comparator.comparingLong(TinyImageStats.FormatBreakdown::savedBytes)
                        .reversed())
                .toList();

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
                formatBreakdown,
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
            List<CompressionRecordView> views,
            String providerId,
            String currentMonth) {
        long monthUsageCount = resolveMonthUsageCount(
                providerId, currentMonth, aggregate.latestRecordUsageCount(), aggregate.latestUsageTimestamp());

        var providerName = provider == null ? settings.getProvider() : provider.displayName();
        var supportedMediaTypes = provider == null
                ? List.<String>of()
                : provider.supportedMediaTypes().stream().sorted().toList();
        var availableProviders = providerRegistry.all().stream()
                .map(item -> new TinyImageStats.ProviderSummary(item.id(), item.displayName(), item.capabilities()))
                .toList();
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
                availableProviders,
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
                aggregate.formatBreakdown(),
                monthUsageCount,
                monthlyQuotaLimit,
                currentMonth,
                haltState == null ? null : haltState.code(),
                haltState == null ? null : haltState.message(),
                Instant.now(),
                views);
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

    private static long nonNull(Long value) {
        return value == null ? 0L : value;
    }

    private static double roundPercent(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static final class FormatAccumulator {
        long count;
        long originalBytes;
        long savedBytes;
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
            List<TinyImageStats.FormatBreakdown> formatBreakdown,
            @Nullable Integer latestRecordUsageCount,
            @Nullable Instant latestUsageTimestamp) {}

    private record CachedAggregate(long indexSeq, String providerId, String usageMonth, RecordAggregate aggregate) {}
}
