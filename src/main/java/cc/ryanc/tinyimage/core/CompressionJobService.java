package cc.ryanc.tinyimage.core;

import static run.halo.app.extension.index.query.Queries.equal;
import static run.halo.app.extension.index.query.Queries.greaterThan;
import static run.halo.app.extension.index.query.Queries.in;
import static run.halo.app.extension.index.query.Queries.isNull;
import static run.halo.app.extension.index.query.Queries.labelExists;
import static run.halo.app.extension.index.query.Queries.labelIn;
import static run.halo.app.extension.index.query.Queries.not;
import static run.halo.app.extension.index.query.Queries.or;

import cc.ryanc.tinyimage.config.ConfigurationStatus;
import cc.ryanc.tinyimage.config.TinyImageSettings;
import cc.ryanc.tinyimage.config.TinyImageSettingsService;
import cc.ryanc.tinyimage.extension.CompressionRecord;
import cc.ryanc.tinyimage.extension.CompressionStatus;
import cc.ryanc.tinyimage.provider.CompressionErrorCodes;
import cc.ryanc.tinyimage.provider.CompressionException;
import cc.ryanc.tinyimage.provider.CompressionOptions;
import cc.ryanc.tinyimage.provider.CompressionProvider;
import cc.ryanc.tinyimage.provider.CompressionProviderRegistry;
import cc.ryanc.tinyimage.provider.ConnectionTestResult;
import cc.ryanc.tinyimage.provider.ProviderHealth;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.Disposable;
import reactor.core.Disposables;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;
import run.halo.app.core.extension.attachment.Attachment;
import run.halo.app.core.extension.attachment.Policy;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.ReactiveExtensionClient;

@Slf4j
@Service
@RequiredArgsConstructor
public class CompressionJobService {

    private static final int BATCH_ENQUEUE_CONCURRENCY = 4;

    private static final int MAX_RATE_LIMIT_RETRIES = 2;

    private static final Duration COVERAGE_CACHE_TTL = Duration.ofSeconds(10);

    private static final Duration BACKUP_RETENTION_SWEEP_INTERVAL = Duration.ofHours(6);

    private static final String LOCAL_POLICY_TEMPLATE_NAME = "local";

    private static final List<String> OPTIMIZED_STATUS_LABELS =
            List.of(AttachmentMetadata.STATUS_COMPRESSED, AttachmentMetadata.STATUS_SKIPPED);

    private static final List<String> BULK_SCAN_EXCLUDED_STATUS_LABELS = List.of(
            AttachmentMetadata.STATUS_COMPRESSED,
            AttachmentMetadata.STATUS_SKIPPED,
            AttachmentMetadata.STATUS_RESTORED);

    private final ReactiveExtensionClient client;

    private final TinyImageSettingsService settingsService;

    private final CompressionProviderRegistry providerRegistry;

    private final AttachmentContentStore contentStore;

    private final CompressionRecordStore recordStore;

    private final AttachmentCompressionService compressionService;

    private final OriginalBackupStore originalBackupStore;

    private final Queue<QueuedJob> queue = new ConcurrentLinkedQueue<>();

    private final Set<PendingRetry> pendingRetries = ConcurrentHashMap.newKeySet();

    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();

    private final Set<Disposable.Swap> activeDisposables = ConcurrentHashMap.newKeySet();

    private final AtomicInteger running = new AtomicInteger();

    private final AtomicReference<QueueHaltState> haltState = new AtomicReference<>();

    private final AtomicReference<CachedCoverage> coverageCache = new AtomicReference<>();

    private final Object pumpLock = new Object();

    private volatile boolean enabled = true;

    private volatile int maxConcurrency = 2;

    public Mono<EnqueueSummary> enqueueAuto(Attachment attachment) {
        return settingsService.getSettings().flatMap(settings -> {
            applySettings(settings);
            if (!settings.isAutoCompress()) {
                return Mono.just(EnqueueSummary.single(EnqueueOutcome.DISABLED));
            }
            return resolveContext(settings).flatMap(context -> {
                if (!context.isReady()) {
                    return Mono.just(EnqueueSummary.single(EnqueueOutcome.NOT_CONFIGURED));
                }
                return enqueueOne(attachment, EnqueueMode.AUTO, context.settings(), context.provider())
                        .map(EnqueueSummary::single);
            });
        });
    }

    public Mono<EnqueueSummary> enqueueNames(List<String> attachmentNames) {
        return requireReadyContext().flatMap(context -> {
            clearHaltState();
            return Flux.fromIterable(attachmentNames)
                    .flatMapSequential(
                            name -> client.fetch(Attachment.class, name)
                                    .flatMap(attachment -> enqueueOne(
                                            attachment, EnqueueMode.MANUAL, context.settings(), context.provider()))
                                    .switchIfEmpty(Mono.just(EnqueueOutcome.NOT_FOUND)),
                            BATCH_ENQUEUE_CONCURRENCY)
                    .collectList()
                    .map(EnqueueSummary::fromOutcomes);
        });
    }

    public Mono<EnqueueSummary> enqueueAllUnprocessed() {
        return requireReadyContext().flatMap(context -> {
            clearHaltState();
            return resolveEligiblePolicyNames(context.settings()).flatMap(localPolicies -> {
                var effectiveMediaTypes = resolveEffectiveMediaTypes(context.settings(), context.provider());
                if (localPolicies.isEmpty() || effectiveMediaTypes.isEmpty()) {
                    return Mono.just(new EnqueueSummary(0, 0, 0, 0, 0));
                }
                var options = buildUnprocessedAttachmentOptions(localPolicies, effectiveMediaTypes, context.settings());
                return client.listAll(Attachment.class, options, Sort.unsorted())
                        .filter(attachment -> isUnprocessedEligible(attachment, context.settings(), context.provider()))
                        .flatMapSequential(
                                attachment -> enqueueOne(
                                        attachment, EnqueueMode.SCAN, context.settings(), context.provider()),
                                BATCH_ENQUEUE_CONCURRENCY)
                        .collectList()
                        .map(EnqueueSummary::fromOutcomes);
            });
        });
    }

    public Mono<EnqueueSummary> enqueueFailed() {
        return requireReadyContext().flatMap(context -> {
            clearHaltState();
            return recordStore
                    .listByStatuses(EnumSet.of(CompressionStatus.FAILED))
                    .mapNotNull(record ->
                            record.getSpec() == null ? null : record.getSpec().getAttachmentName())
                    .filter(StringUtils::hasText)
                    .collect(LinkedHashSet<String>::new, Set::add)
                    .flatMap(names -> {
                        if (names.isEmpty()) {
                            return Mono.just(new EnqueueSummary(0, 0, 0, 0, 0));
                        }
                        return Flux.fromIterable(names)
                                .flatMapSequential(
                                        name -> client.fetch(Attachment.class, name)
                                                .flatMap(attachment -> enqueueOne(
                                                        attachment,
                                                        EnqueueMode.MANUAL,
                                                        context.settings(),
                                                        context.provider()))
                                                .switchIfEmpty(Mono.just(EnqueueOutcome.NOT_FOUND)),
                                        BATCH_ENQUEUE_CONCURRENCY)
                                .collectList()
                                .map(EnqueueSummary::fromOutcomes);
                    });
        });
    }

    public Mono<CancelSummary> cancelPending() {
        var cancelledJobs = new ArrayList<QueuedJob>();
        var timersToCancel = new ArrayList<Disposable.Swap>();
        synchronized (pumpLock) {
            QueuedJob job;
            while ((job = queue.poll()) != null) {
                cancelledJobs.add(job);
                inFlight.remove(job.key());
            }
            for (var pending : new ArrayList<>(pendingRetries)) {
                if (pendingRetries.remove(pending)) {
                    cancelledJobs.add(pending.job());
                    inFlight.remove(pending.job().key());
                    timersToCancel.add(pending.timer());
                }
            }
            clearHaltState();
        }
        for (var timer : timersToCancel) {
            timer.dispose();
            activeDisposables.remove(timer);
        }
        return Flux.fromIterable(cancelledJobs)
                .flatMap(job -> recordStore.deleteIfQueued(job.recordName()), BATCH_ENQUEUE_CONCURRENCY)
                .then(Mono.fromSupplier(() -> new CancelSummary(cancelledJobs.size(), running.get())));
    }

    public Mono<ConnectionTestResult> testActiveProviderConnection() {
        return resolveConfiguration().flatMap(context -> {
            if (context.provider() == null) {
                return Mono.just(new ConnectionTestResult(
                        context.settings().getProvider(),
                        context.settings().getProvider(),
                        false,
                        ConfigurationStatus.PROVIDER_UNAVAILABLE.getCode(),
                        context.health().message(),
                        null,
                        null,
                        null));
            }
            return context.provider().testConnection().doOnNext(result -> {
                if (result.ok()) {
                    clearHaltState();
                }
            });
        });
    }

    public Mono<LibraryCoverage> computeLibraryCoverage(
            TinyImageSettings settings, @Nullable CompressionProvider provider) {
        if (provider == null) {
            return Mono.just(new LibraryCoverage(0, 0, 0));
        }
        var effectiveMediaTypes = resolveEffectiveMediaTypes(settings, provider);
        if (effectiveMediaTypes.isEmpty()) {
            return Mono.just(new LibraryCoverage(0, 0, 0));
        }
        var cacheKey = new CoverageCacheKey(
                provider.id(),
                effectiveMediaTypes,
                settings.minFileSizeBytes(),
                settings.normalizedExcludedPolicyNames(),
                settings.normalizedExcludedGroupNames());
        var now = Instant.now();
        var cached = coverageCache.get();
        if (cached != null
                && cached.key().equals(cacheKey)
                && now.isBefore(cached.computedAt().plus(COVERAGE_CACHE_TTL))) {
            return Mono.just(cached.coverage());
        }
        return resolveEligiblePolicyNames(settings).flatMap(localPolicies -> {
            if (localPolicies.isEmpty()) {
                var empty = new LibraryCoverage(0, 0, 0);
                coverageCache.set(new CachedCoverage(cacheKey, empty, Instant.now()));
                return Mono.just(empty);
            }
            var eligibleOptions = buildEligibleAttachmentOptions(localPolicies, effectiveMediaTypes, settings);
            var optimizedOptions = buildOptimizedAttachmentOptions(localPolicies, effectiveMediaTypes, settings);
            var unprocessedOptions = buildUnprocessedAttachmentOptions(localPolicies, effectiveMediaTypes, settings);
            return Mono.zip(
                            client.countBy(Attachment.class, eligibleOptions),
                            client.countBy(Attachment.class, optimizedOptions),
                            client.countBy(Attachment.class, unprocessedOptions))
                    .map(tuple -> {
                        var coverage = new LibraryCoverage(tuple.getT1(), tuple.getT2(), tuple.getT3());
                        coverageCache.set(new CachedCoverage(cacheKey, coverage, Instant.now()));
                        return coverage;
                    });
        });
    }

    public void invalidateLibraryCoverageCache() {
        coverageCache.set(null);
    }

    public Mono<Resolution> resolveConfiguration() {
        return settingsService.getSettings().flatMap(settings -> {
            applySettings(settings);
            return resolveContext(settings);
        });
    }

    public boolean tryAcquireAttachment(String attachmentName) {
        return StringUtils.hasText(attachmentName) && inFlight.add(jobKey(attachmentName));
    }

    public boolean isAttachmentInFlight(String attachmentName) {
        return StringUtils.hasText(attachmentName) && inFlight.contains(jobKey(attachmentName));
    }

    public void releaseAttachment(String attachmentName) {
        if (StringUtils.hasText(attachmentName)) {
            inFlight.remove(jobKey(attachmentName));
        }
    }

    @Nullable
    public QueueHaltState currentHaltState() {
        return haltState.get();
    }

    public void clearHaltState() {
        haltState.set(null);
    }

    public void start() {
        enabled = true;
        clearHaltState();
        var recovery = Disposables.swap();
        activeDisposables.add(recovery);
        recovery.update(recoverInterrupted()
                .doFinally(signal -> activeDisposables.remove(recovery))
                .subscribe(
                        ignored -> {},
                        error -> log.warn("Failed to recover interrupted compression jobs: {}", error.getMessage())));
        if (recovery.isDisposed()) {
            activeDisposables.remove(recovery);
        }
        var retentionSweep = Disposables.swap();
        activeDisposables.add(retentionSweep);
        retentionSweep.update(Flux.interval(BACKUP_RETENTION_SWEEP_INTERVAL)
                .concatMap(ignored -> purgeExpiredBackups().onErrorResume(error -> {
                    log.warn("Scheduled recycle bin cleanup failed: {}", error.getMessage());
                    return Mono.empty();
                }))
                .doFinally(signal -> activeDisposables.remove(retentionSweep))
                .subscribe());
        if (retentionSweep.isDisposed()) {
            activeDisposables.remove(retentionSweep);
        }
    }

    public void stop() {
        List<Disposable.Swap> disposablesToCancel;
        synchronized (pumpLock) {
            enabled = false;
            queue.clear();
            pendingRetries.clear();
            clearHaltState();
            disposablesToCancel = new ArrayList<>(activeDisposables);
            activeDisposables.clear();
        }
        for (var disposable : disposablesToCancel) {
            disposable.dispose();
        }
        running.set(0);
        inFlight.clear();
        coverageCache.set(null);
    }

    private Mono<Resolution> requireReadyContext() {
        return resolveConfiguration().flatMap(context -> {
            if (context.isReady()) {
                return Mono.just(context);
            }
            return Mono.error(new CompressionException(
                    context.health().status().getCode(),
                    CompressionException.ErrorScope.JOB,
                    context.health().message()));
        });
    }

    private Mono<Resolution> resolveContext(TinyImageSettings settings) {
        var provider = providerRegistry.find(settings.getProvider()).orElse(null);
        if (provider == null) {
            return Mono.just(
                    new Resolution(settings, null, ProviderHealth.of(ConfigurationStatus.PROVIDER_UNAVAILABLE)));
        }
        return provider.checkConfiguration().map(health -> new Resolution(settings, provider, health));
    }

    private Mono<EnqueueOutcome> enqueueOne(
            Attachment attachment,
            EnqueueMode mode,
            TinyImageSettings settings,
            @Nullable CompressionProvider provider) {
        if (!enabled || haltState.get() != null) {
            return Mono.just(EnqueueOutcome.DISABLED);
        }
        if (provider == null) {
            return Mono.just(EnqueueOutcome.NOT_CONFIGURED);
        }
        var status = AttachmentMetadata.normalizeStatus(AttachmentMetadata.status(attachment));
        if (AttachmentMetadata.STATUS_COMPRESSED.equals(status) || AttachmentMetadata.STATUS_SKIPPED.equals(status)) {
            return Mono.just(EnqueueOutcome.ALREADY_PROCESSED);
        }
        if (AttachmentMetadata.STATUS_RESTORED.equals(status) && mode != EnqueueMode.MANUAL) {
            return Mono.just(EnqueueOutcome.ALREADY_PROCESSED);
        }
        if (AttachmentMetadata.STATUS_FAILED.equals(status) && mode == EnqueueMode.AUTO) {
            return Mono.just(EnqueueOutcome.ALREADY_PROCESSED);
        }
        var mediaType =
                attachment.getSpec() == null ? null : attachment.getSpec().getMediaType();
        if (!provider.supports(mediaType)) {
            return Mono.just(EnqueueOutcome.UNSUPPORTED_MEDIA_TYPE);
        }
        if (mode != EnqueueMode.MANUAL && !settings.isMediaTypeEnabled(mediaType)) {
            return Mono.just(EnqueueOutcome.UNSUPPORTED_MEDIA_TYPE);
        }
        if (!contentStore.supports(attachment)) {
            return Mono.just(EnqueueOutcome.STORAGE_UNSUPPORTED);
        }
        if (mode != EnqueueMode.MANUAL && isExcludedByScope(attachment, settings)) {
            return Mono.just(EnqueueOutcome.EXCLUDED);
        }
        var knownSize =
                attachment.getSpec() == null ? null : attachment.getSpec().getSize();
        long minBytes = settings.minFileSizeBytes();
        if (mode != EnqueueMode.MANUAL && minBytes > 0 && knownSize != null && knownSize > 0 && knownSize < minBytes) {
            return Mono.just(EnqueueOutcome.BELOW_MIN_SIZE);
        }
        var attachmentName = attachment.getMetadata().getName();
        var providerId = provider.id();
        var key = jobKey(attachmentName);
        if (!inFlight.add(key)) {
            return Mono.just(EnqueueOutcome.IN_PROGRESS);
        }
        var options = settings.toCompressionOptions();
        return recordStore
                .markQueued(attachment, providerId, knownSize)
                .doFinally(signal -> {
                    if (signal == SignalType.ON_ERROR || signal == SignalType.CANCEL) {
                        inFlight.remove(key);
                    }
                })
                .flatMap(record -> {
                    var recordName = record.getMetadata().getName();
                    boolean accepted;
                    synchronized (pumpLock) {
                        if (enabled && haltState.get() == null) {
                            queue.offer(new QueuedJob(
                                    key,
                                    recordName,
                                    attachmentName,
                                    providerId,
                                    options,
                                    settings.isBackupOriginal(),
                                    0));
                            accepted = true;
                        } else {
                            inFlight.remove(key);
                            accepted = false;
                        }
                    }
                    if (!accepted) {
                        return recordStore.deleteIfQueued(recordName).thenReturn(EnqueueOutcome.DISABLED);
                    }
                    pump();
                    return Mono.just(EnqueueOutcome.QUEUED);
                });
    }

    private boolean isEligibleAttachment(
            Attachment attachment, TinyImageSettings settings, CompressionProvider provider) {
        var mediaType =
                attachment.getSpec() == null ? null : attachment.getSpec().getMediaType();
        if (!provider.supports(mediaType) || !settings.isMediaTypeEnabled(mediaType)) {
            return false;
        }
        if (!contentStore.supports(attachment)) {
            return false;
        }
        if (isExcludedByScope(attachment, settings)) {
            return false;
        }
        long minBytes = settings.minFileSizeBytes();
        var knownSize =
                attachment.getSpec() == null ? null : attachment.getSpec().getSize();
        return minBytes <= 0 || knownSize == null || knownSize <= 0 || knownSize >= minBytes;
    }

    private boolean isUnprocessedEligible(
            Attachment attachment, TinyImageSettings settings, CompressionProvider provider) {
        return !AttachmentMetadata.isExcludedFromBulkScan(attachment)
                && isEligibleAttachment(attachment, settings, provider);
    }

    private static boolean isExcludedByScope(Attachment attachment, TinyImageSettings settings) {
        if (attachment.getSpec() == null) {
            return false;
        }
        return settings.isPolicyExcluded(attachment.getSpec().getPolicyName())
                || settings.isGroupExcluded(attachment.getSpec().getGroupName());
    }

    private Mono<List<String>> resolveEligiblePolicyNames(TinyImageSettings settings) {
        var options = ListOptions.builder()
                .fieldQuery(isNull("metadata.deletionTimestamp"))
                .build();
        return client.listAll(Policy.class, options, Sort.unsorted())
                .filter(policy -> policy.getSpec() != null
                        && LOCAL_POLICY_TEMPLATE_NAME.equals(policy.getSpec().getTemplateName())
                        && policy.getMetadata() != null
                        && StringUtils.hasText(policy.getMetadata().getName())
                        && !settings.isPolicyExcluded(policy.getMetadata().getName()))
                .map(policy -> policy.getMetadata().getName())
                .collectList();
    }

    private static Set<String> resolveEffectiveMediaTypes(TinyImageSettings settings, CompressionProvider provider) {
        var supported = provider.supportedMediaTypes();
        if (supported == null || supported.isEmpty()) {
            return Set.of();
        }
        var configured = settings.normalizedMediaTypes();
        if (configured.isEmpty()) {
            return Set.of();
        }
        var effective = new LinkedHashSet<String>();
        for (var type : configured) {
            if (supported.contains(type)) {
                effective.add(type);
            }
        }
        return effective;
    }

    private static ListOptions.ListOptionsBuilder baseEligibleBuilder(
            List<String> localPolicies, Set<String> effectiveMediaTypes, TinyImageSettings settings) {
        List<Object> policyValues = new ArrayList<>(localPolicies);
        List<Object> mediaTypeValues = new ArrayList<>(effectiveMediaTypes);
        var builder = ListOptions.builder()
                .fieldQuery(isNull("metadata.deletionTimestamp"))
                .andQuery(in("spec.policyName", policyValues))
                .andQuery(in("spec.mediaType", mediaTypeValues));
        long minBytes = settings.minFileSizeBytes();
        if (minBytes > 0) {
            builder.andQuery(or(isNull("spec.size"), equal("spec.size", 0L), greaterThan("spec.size", minBytes - 1)));
        }
        var excludedGroups = settings.normalizedExcludedGroupNames();
        if (!excludedGroups.isEmpty()) {
            List<Object> groupValues = new ArrayList<>(excludedGroups);
            builder.andQuery(or(isNull("spec.groupName"), not(in("spec.groupName", groupValues))));
        }
        return builder;
    }

    private static ListOptions buildEligibleAttachmentOptions(
            List<String> localPolicies, Set<String> effectiveMediaTypes, TinyImageSettings settings) {
        return baseEligibleBuilder(localPolicies, effectiveMediaTypes, settings).build();
    }

    private static ListOptions buildOptimizedAttachmentOptions(
            List<String> localPolicies, Set<String> effectiveMediaTypes, TinyImageSettings settings) {
        return baseEligibleBuilder(localPolicies, effectiveMediaTypes, settings)
                .andQuery(labelIn(AttachmentMetadata.STATUS, OPTIMIZED_STATUS_LABELS))
                .build();
    }

    private static ListOptions buildUnprocessedAttachmentOptions(
            List<String> localPolicies, Set<String> effectiveMediaTypes, TinyImageSettings settings) {
        return baseEligibleBuilder(localPolicies, effectiveMediaTypes, settings)
                .andQuery(or(
                        not(labelExists(AttachmentMetadata.STATUS)),
                        not(labelIn(AttachmentMetadata.STATUS, BULK_SCAN_EXCLUDED_STATUS_LABELS))))
                .build();
    }

    private Mono<Void> recoverInterrupted() {
        var recoverJobs = settingsService
                .getSettings()
                .doOnNext(this::applySettings)
                .flatMapMany(settings -> recordStore
                        .listByStatuses(EnumSet.of(CompressionStatus.QUEUED, CompressionStatus.RUNNING))
                        .concatMap(record -> resumeRecord(record, settings)))
                .then();
        return recoverJobs
                .then(Mono.defer(this::reconcileMissingBackups))
                .then(Mono.defer(this::purgeExpiredBackups))
                .then();
    }

    public Mono<Long> purgeExpiredBackups() {
        return settingsService.getSettings().flatMap(settings -> {
            int retentionDays = settings.getBackupRetentionDays();
            if (retentionDays <= 0) {
                return Mono.just(0L);
            }
            var cutoff = Instant.now().minus(Duration.ofDays(retentionDays));
            return recordStore
                    .listBackups()
                    .filter(record -> isExpiredBackup(record, cutoff))
                    .flatMap(
                            record -> {
                                var recordName = record.getMetadata() == null
                                        ? null
                                        : record.getMetadata().getName();
                                var backupFile = record.getSpec() == null
                                        ? null
                                        : record.getSpec().getBackupFileName();
                                var attachmentName = record.getSpec() == null
                                        ? null
                                        : record.getSpec().getAttachmentName();
                                if (!StringUtils.hasText(recordName) || !StringUtils.hasText(backupFile)) {
                                    return Mono.empty();
                                }
                                boolean acquired = false;
                                if (StringUtils.hasText(attachmentName)) {
                                    if (!tryAcquireAttachment(attachmentName)) {
                                        return Mono.empty();
                                    }
                                    acquired = true;
                                }
                                final boolean releaseLock = acquired;
                                var released = new AtomicBoolean(false);
                                Runnable release = () -> {
                                    if (releaseLock && released.compareAndSet(false, true)) {
                                        releaseAttachment(attachmentName);
                                    }
                                };
                                return originalBackupStore
                                        .delete(backupFile)
                                        .then(Mono.defer(() -> recordStore.clearBackup(recordName)))
                                        .thenReturn(1L)
                                        .onErrorResume(error -> {
                                            log.warn(
                                                    "Failed to purge expired backup on record {}: {}",
                                                    recordName,
                                                    error.getMessage());
                                            return Mono.empty();
                                        })
                                        .doOnTerminate(release)
                                        .doOnCancel(release);
                            },
                            BATCH_ENQUEUE_CONCURRENCY)
                    .count()
                    .doOnNext(purged -> {
                        if (purged > 0) {
                            log.info(
                                    "Auto-purged {} expired recycle bin backup(s) older than {} days",
                                    purged,
                                    retentionDays);
                        }
                    });
        });
    }

    private static boolean isExpiredBackup(CompressionRecord record, Instant cutoff) {
        var spec = record.getSpec();
        if (spec == null || !StringUtils.hasText(spec.getBackupFileName())) {
            return false;
        }
        var createdAt = spec.getBackupCreatedAt() != null ? spec.getBackupCreatedAt() : spec.getFinishedAt();
        return createdAt != null && createdAt.isBefore(cutoff);
    }

    Mono<Void> reconcileMissingBackups() {
        return recordStore
                .listBackups()
                .flatMap(
                        record -> {
                            var recordName = record.getMetadata() == null
                                    ? null
                                    : record.getMetadata().getName();
                            var backupFile = record.getSpec() == null
                                    ? null
                                    : record.getSpec().getBackupFileName();
                            if (!StringUtils.hasText(recordName) || !StringUtils.hasText(backupFile)) {
                                return Mono.empty();
                            }
                            return originalBackupStore
                                    .exists(backupFile)
                                    .filter(exists -> !exists)
                                    .flatMap(ignored -> {
                                        var attachmentName = record.getSpec() == null
                                                ? null
                                                : record.getSpec().getAttachmentName();
                                        Mono<Boolean> restoredCheck = StringUtils.hasText(attachmentName)
                                                ? client.fetch(Attachment.class, attachmentName)
                                                        .map(AttachmentMetadata::isRestored)
                                                        .defaultIfEmpty(false)
                                                        .onErrorReturn(false)
                                                : Mono.just(false);
                                        return restoredCheck.flatMap(isRestored -> {
                                            if (isRestored) {
                                                log.info(
                                                        "Reconciling record {} to RESTORED because attachment {} is already restored and backup file is gone",
                                                        recordName,
                                                        attachmentName);
                                                return recordStore
                                                        .markRestored(recordName, Instant.now())
                                                        .onErrorResume(error -> Mono.empty())
                                                        .then();
                                            }
                                            log.info(
                                                    "Clearing stale recycle bin metadata on record {} because backup file is missing",
                                                    recordName);
                                            return recordStore
                                                    .clearBackup(recordName)
                                                    .onErrorResume(error -> Mono.empty())
                                                    .then();
                                        });
                                    });
                        },
                        BATCH_ENQUEUE_CONCURRENCY)
                .then();
    }

    private Mono<Void> resumeRecord(CompressionRecord record, TinyImageSettings settings) {
        var spec = record.getSpec();
        var recordName = record.getMetadata().getName();
        if (spec == null || !StringUtils.hasText(spec.getAttachmentName())) {
            return recordStore
                    .markFailed(recordName, CompressionErrorCodes.ATTACHMENT_NOT_FOUND, "附件不存在")
                    .then();
        }
        var attachmentName = spec.getAttachmentName();
        var fallbackProvider =
                providerRegistry.defaultProvider().map(CompressionProvider::id).orElse(settings.getProvider());
        var providerId = StringUtils.hasText(spec.getProvider()) ? spec.getProvider() : fallbackProvider;
        if (providerRegistry.find(providerId).isEmpty()) {
            return recordStore
                    .markFailed(recordName, CompressionErrorCodes.PROVIDER_UNAVAILABLE, "压缩平台不可用")
                    .then();
        }
        var key = jobKey(attachmentName);
        if (!inFlight.add(key)) {
            return Mono.empty();
        }
        var enqueued = new boolean[] {false};
        return client.fetch(Attachment.class, attachmentName)
                .switchIfEmpty(Mono.defer(() -> recordStore
                        .markFailed(recordName, CompressionErrorCodes.ATTACHMENT_NOT_FOUND, "附件不存在")
                        .then(Mono.empty())))
                .flatMap(attachment -> recordStore.requeueForRecovery(recordName))
                .flatMap(ignored -> {
                    boolean accepted;
                    synchronized (pumpLock) {
                        if (enabled && haltState.get() == null) {
                            queue.offer(new QueuedJob(
                                    key,
                                    recordName,
                                    attachmentName,
                                    providerId,
                                    settings.toCompressionOptions(),
                                    settings.isBackupOriginal(),
                                    0));
                            enqueued[0] = true;
                            accepted = true;
                        } else {
                            accepted = false;
                        }
                    }
                    if (!accepted) {
                        return recordStore.deleteIfQueued(recordName);
                    }
                    pump();
                    return Mono.empty();
                })
                .doFinally(signal -> {
                    if (!enqueued[0]) {
                        inFlight.remove(key);
                    }
                })
                .then();
    }

    private void pump() {
        synchronized (pumpLock) {
            while (enabled && haltState.get() == null && running.get() < maxConcurrency) {
                var job = queue.poll();
                if (job == null) {
                    return;
                }
                running.incrementAndGet();
                boolean willRetry = job.attempt() < MAX_RATE_LIMIT_RETRIES;
                var swap = Disposables.swap();
                var slotReleased = new AtomicBoolean(false);
                var handedOffToRetry = new AtomicBoolean(false);
                activeDisposables.add(swap);
                swap.update(compressionService
                        .process(
                                job.recordName(),
                                job.attachmentName(),
                                job.providerId(),
                                job.options(),
                                job.backupOriginal(),
                                willRetry)
                        .doFinally(signal -> finishJobSlot(job.key(), swap, slotReleased, handedOffToRetry.get()))
                        .subscribe(
                                outcome -> handleJobOutcome(job, outcome, handedOffToRetry),
                                error -> log.warn(
                                        "Compression job errored for attachment {}: {}",
                                        job.attachmentName(),
                                        error.getMessage())));
                if (swap.isDisposed()) {
                    activeDisposables.remove(swap);
                }
            }
        }
    }

    private void handleJobOutcome(
            QueuedJob job, AttachmentCompressionService.ProcessOutcome outcome, AtomicBoolean handedOffToRetry) {
        if (outcome.status() == AttachmentCompressionService.ProcessOutcome.Status.RATE_LIMITED
                && job.attempt() < MAX_RATE_LIMIT_RETRIES) {
            int nextAttempt = job.attempt() + 1;
            Duration delay = Duration.ofSeconds(nextAttempt == 1 ? 2 : 5);
            if (scheduleRetry(job.nextAttempt(), delay)) {
                handedOffToRetry.set(true);
            } else {
                deleteQueuedRecordAsync(job.recordName());
            }
            return;
        }
        if (outcome.status() == AttachmentCompressionService.ProcessOutcome.Status.CIRCUIT_BROKEN) {
            haltQueue(
                    outcome.errorCode() == null ? CompressionErrorCodes.QUEUE_HALTED : outcome.errorCode(),
                    outcome.errorMessage() == null ? "平台返回不可恢复错误，队列已暂停" : outcome.errorMessage());
        }
    }

    private boolean scheduleRetry(QueuedJob retryJob, Duration delay) {
        var timer = Disposables.swap();
        var pending = new PendingRetry(retryJob, timer);
        synchronized (pumpLock) {
            if (!enabled || haltState.get() != null) {
                return false;
            }
            pendingRetries.add(pending);
            activeDisposables.add(timer);
        }
        timer.update(Mono.delay(delay)
                .doFinally(signal -> {
                    activeDisposables.remove(timer);
                    if (signal == SignalType.CANCEL || signal == SignalType.ON_ERROR) {
                        synchronized (pumpLock) {
                            if (pendingRetries.remove(pending)) {
                                inFlight.remove(retryJob.key());
                            }
                        }
                    }
                })
                .subscribe(ignored -> {
                    boolean requeued;
                    synchronized (pumpLock) {
                        if (!pendingRetries.remove(pending)) {
                            return;
                        }
                        if (enabled && haltState.get() == null) {
                            queue.offer(retryJob);
                            requeued = true;
                        } else {
                            inFlight.remove(retryJob.key());
                            requeued = false;
                        }
                    }
                    if (!requeued) {
                        deleteQueuedRecordAsync(retryJob.recordName());
                        return;
                    }
                    pump();
                }));
        if (timer.isDisposed()) {
            activeDisposables.remove(timer);
        }
        return true;
    }

    private void haltQueue(String errorCode, String errorMessage) {
        var drained = new ArrayList<QueuedJob>();
        var timersToCancel = new ArrayList<Disposable.Swap>();
        synchronized (pumpLock) {
            haltState.set(new QueueHaltState(errorCode, errorMessage));
            QueuedJob remaining;
            while ((remaining = queue.poll()) != null) {
                drained.add(remaining);
                inFlight.remove(remaining.key());
            }
            for (var pending : new ArrayList<>(pendingRetries)) {
                if (pendingRetries.remove(pending)) {
                    drained.add(pending.job());
                    inFlight.remove(pending.job().key());
                    timersToCancel.add(pending.timer());
                }
            }
        }
        for (var timer : timersToCancel) {
            timer.dispose();
            activeDisposables.remove(timer);
        }
        if (!drained.isEmpty()) {
            log.warn("Circuit breaker triggered ({}): cancelled {} queued jobs", errorCode, drained.size());
            var cleanup = Disposables.swap();
            activeDisposables.add(cleanup);
            cleanup.update(Flux.fromIterable(drained)
                    .flatMap(job -> recordStore.deleteIfQueued(job.recordName()), BATCH_ENQUEUE_CONCURRENCY)
                    .doFinally(signal -> activeDisposables.remove(cleanup))
                    .subscribe(
                            ignored -> {},
                            error -> log.warn("Failed to clean up halted queue records: {}", error.getMessage())));
            if (cleanup.isDisposed()) {
                activeDisposables.remove(cleanup);
            }
        }
    }

    private void deleteQueuedRecordAsync(String recordName) {
        var cleanup = Disposables.swap();
        activeDisposables.add(cleanup);
        cleanup.update(recordStore
                .deleteIfQueued(recordName)
                .doFinally(signal -> activeDisposables.remove(cleanup))
                .subscribe(
                        ignored -> {},
                        error -> log.debug("Failed to clean up queued record {}: {}", recordName, error.getMessage())));
        if (cleanup.isDisposed()) {
            activeDisposables.remove(cleanup);
        }
    }

    private void finishJobSlot(String key, Disposable.Swap swap, AtomicBoolean slotReleased, boolean handedOffToRetry) {
        if (!slotReleased.compareAndSet(false, true)) {
            return;
        }
        running.updateAndGet(current -> Math.max(0, current - 1));
        activeDisposables.remove(swap);
        if (!handedOffToRetry) {
            inFlight.remove(key);
            invalidateLibraryCoverageCache();
        }
        if (enabled && haltState.get() == null) {
            pump();
        }
    }

    private void applySettings(TinyImageSettings settings) {
        maxConcurrency = Math.max(1, Math.min(settings.getMaxConcurrency(), 4));
    }

    private static String jobKey(String attachmentName) {
        return attachmentName;
    }

    public record Resolution(
            TinyImageSettings settings, @Nullable CompressionProvider provider, ProviderHealth health) {
        public boolean isReady() {
            return provider != null && health.isReady();
        }
    }

    public record CancelSummary(int cancelled, int running) {}

    public record LibraryCoverage(long eligibleCount, long optimizedCount, long unprocessedCount) {}

    public record QueueHaltState(String code, String message) {}

    private record CoverageCacheKey(
            String providerId,
            Set<String> effectiveMediaTypes,
            long minFileSizeBytes,
            Set<String> excludedPolicies,
            Set<String> excludedGroups) {}

    private record CachedCoverage(CoverageCacheKey key, LibraryCoverage coverage, Instant computedAt) {}

    private record PendingRetry(QueuedJob job, Disposable.Swap timer) {}

    private record QueuedJob(
            String key,
            String recordName,
            String attachmentName,
            String providerId,
            CompressionOptions options,
            boolean backupOriginal,
            int attempt) {
        QueuedJob nextAttempt() {
            return new QueuedJob(key, recordName, attachmentName, providerId, options, backupOriginal, attempt + 1);
        }
    }
}
