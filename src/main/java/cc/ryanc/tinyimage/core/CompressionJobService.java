package cc.ryanc.tinyimage.core;

import static run.halo.app.extension.index.query.Queries.isNull;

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
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.ReactiveExtensionClient;

@Slf4j
@Service
@RequiredArgsConstructor
public class CompressionJobService {

    private static final int BATCH_ENQUEUE_CONCURRENCY = 4;

    private static final int MAX_RATE_LIMIT_RETRIES = 2;

    private static final Duration COVERAGE_CACHE_TTL = Duration.ofSeconds(10);

    private final ReactiveExtensionClient client;

    private final TinyImageSettingsService settingsService;

    private final CompressionProviderRegistry providerRegistry;

    private final AttachmentContentStore contentStore;

    private final CompressionRecordStore recordStore;

    private final AttachmentCompressionService compressionService;

    private final OriginalBackupStore originalBackupStore;

    private final Queue<QueuedJob> queue = new ConcurrentLinkedQueue<>();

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
            return client.listAll(Attachment.class, activeAttachmentOptions(), Sort.unsorted())
                    .filter(attachment -> isUnprocessedEligible(attachment, context.settings(), context.provider()))
                    .flatMapSequential(
                            attachment ->
                                    enqueueOne(attachment, EnqueueMode.SCAN, context.settings(), context.provider()),
                            BATCH_ENQUEUE_CONCURRENCY)
                    .collectList()
                    .map(EnqueueSummary::fromOutcomes);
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
        synchronized (pumpLock) {
            QueuedJob job;
            while ((job = queue.poll()) != null) {
                cancelledJobs.add(job);
                inFlight.remove(job.key());
            }
            clearHaltState();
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
            return Mono.just(new LibraryCoverage(0, 0));
        }
        var cacheKey =
                new CoverageCacheKey(provider.id(), settings.normalizedMediaTypes(), settings.minFileSizeBytes());
        var now = Instant.now();
        var cached = coverageCache.get();
        if (cached != null
                && cached.key().equals(cacheKey)
                && now.isBefore(cached.computedAt().plus(COVERAGE_CACHE_TTL))) {
            return Mono.just(cached.coverage());
        }
        return client.listAll(Attachment.class, activeAttachmentOptions(), Sort.unsorted())
                .reduce(new long[] {0L, 0L}, (acc, attachment) -> {
                    if (isEligibleAttachment(attachment, settings, provider)) {
                        acc[0]++;
                        if (!AttachmentMetadata.isProcessed(attachment)) {
                            acc[1]++;
                        }
                    }
                    return acc;
                })
                .map(acc -> {
                    var coverage = new LibraryCoverage(acc[0], acc[1]);
                    coverageCache.set(new CachedCoverage(cacheKey, coverage, Instant.now()));
                    return coverage;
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
    }

    public void stop() {
        enabled = false;
        queue.clear();
        for (var disposable : new ArrayList<>(activeDisposables)) {
            disposable.dispose();
        }
        activeDisposables.clear();
        inFlight.clear();
        coverageCache.set(null);
        clearHaltState();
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
                .map(record -> {
                    var recordName = record.getMetadata().getName();
                    queue.offer(new QueuedJob(
                            key, recordName, attachmentName, providerId, options, settings.isBackupOriginal(), 0));
                    pump();
                    return EnqueueOutcome.QUEUED;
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
        long minBytes = settings.minFileSizeBytes();
        var knownSize =
                attachment.getSpec() == null ? null : attachment.getSpec().getSize();
        return minBytes <= 0 || knownSize == null || knownSize <= 0 || knownSize >= minBytes;
    }

    private boolean isUnprocessedEligible(
            Attachment attachment, TinyImageSettings settings, CompressionProvider provider) {
        return !AttachmentMetadata.isProcessed(attachment) && isEligibleAttachment(attachment, settings, provider);
    }

    private Mono<Void> recoverInterrupted() {
        var recoverJobs = settingsService
                .getSettings()
                .doOnNext(this::applySettings)
                .flatMapMany(settings -> recordStore
                        .listByStatuses(EnumSet.of(CompressionStatus.QUEUED, CompressionStatus.RUNNING))
                        .concatMap(record -> resumeRecord(record, settings)))
                .then();
        return recoverJobs.then(Mono.defer(this::reconcileMissingBackups));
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
                                        log.info(
                                                "Clearing stale recycle bin metadata on record {} because backup file is missing",
                                                recordName);
                                        return recordStore
                                                .clearBackup(recordName)
                                                .onErrorResume(error -> Mono.empty())
                                                .then();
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
                .doOnNext(ignored -> {
                    enqueued[0] = true;
                    queue.offer(new QueuedJob(
                            key,
                            recordName,
                            attachmentName,
                            providerId,
                            settings.toCompressionOptions(),
                            settings.isBackupOriginal(),
                            0));
                    pump();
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
                activeDisposables.add(swap);
                swap.update(compressionService
                        .process(
                                job.recordName(),
                                job.attachmentName(),
                                job.providerId(),
                                job.options(),
                                job.backupOriginal(),
                                willRetry)
                        .subscribe(outcome -> handleJobOutcome(job, outcome, swap), error -> {
                            log.warn(
                                    "Compression job errored for attachment {}: {}",
                                    job.attachmentName(),
                                    error.getMessage());
                            finishJobSlot(job.key(), swap);
                        }));
                if (swap.isDisposed()) {
                    activeDisposables.remove(swap);
                }
            }
        }
    }

    private void handleJobOutcome(
            QueuedJob job, AttachmentCompressionService.ProcessOutcome outcome, Disposable.Swap swap) {
        if (outcome.status() == AttachmentCompressionService.ProcessOutcome.Status.RATE_LIMITED
                && enabled
                && job.attempt() < MAX_RATE_LIMIT_RETRIES) {
            running.decrementAndGet();
            activeDisposables.remove(swap);
            int nextAttempt = job.attempt() + 1;
            Duration delay = Duration.ofSeconds(nextAttempt == 1 ? 2 : 5);
            scheduleRetry(job.nextAttempt(), delay);
            pump();
            return;
        }
        if (outcome.status() == AttachmentCompressionService.ProcessOutcome.Status.CIRCUIT_BROKEN) {
            haltQueue(
                    outcome.errorCode() == null ? CompressionErrorCodes.QUEUE_HALTED : outcome.errorCode(),
                    outcome.errorMessage() == null ? "平台返回不可恢复错误，队列已暂停" : outcome.errorMessage());
        }
        finishJobSlot(job.key(), swap);
    }

    private void scheduleRetry(QueuedJob retryJob, Duration delay) {
        var timer = Disposables.swap();
        activeDisposables.add(timer);
        timer.update(Mono.delay(delay)
                .doFinally(signal -> {
                    activeDisposables.remove(timer);
                    if (signal == SignalType.CANCEL || signal == SignalType.ON_ERROR) {
                        inFlight.remove(retryJob.key());
                    }
                })
                .subscribe(ignored -> {
                    if (!enabled || haltState.get() != null) {
                        inFlight.remove(retryJob.key());
                        recordStore.deleteIfQueued(retryJob.recordName()).subscribe();
                        return;
                    }
                    queue.offer(retryJob);
                    pump();
                }));
        if (timer.isDisposed()) {
            activeDisposables.remove(timer);
        }
    }

    private void haltQueue(String errorCode, String errorMessage) {
        var drained = new ArrayList<QueuedJob>();
        synchronized (pumpLock) {
            haltState.set(new QueueHaltState(errorCode, errorMessage));
            QueuedJob remaining;
            while ((remaining = queue.poll()) != null) {
                drained.add(remaining);
                inFlight.remove(remaining.key());
            }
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

    private void finishJobSlot(String key, Disposable.Swap swap) {
        running.decrementAndGet();
        inFlight.remove(key);
        activeDisposables.remove(swap);
        invalidateLibraryCoverageCache();
        if (enabled && haltState.get() == null) {
            pump();
        }
    }

    private static ListOptions activeAttachmentOptions() {
        return ListOptions.builder()
                .fieldQuery(isNull("metadata.deletionTimestamp"))
                .build();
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

    public record LibraryCoverage(long eligibleCount, long unprocessedCount) {}

    public record QueueHaltState(String code, String message) {}

    private record CoverageCacheKey(String providerId, Set<String> enabledMediaTypes, long minFileSizeBytes) {}

    private record CachedCoverage(CoverageCacheKey key, LibraryCoverage coverage, Instant computedAt) {}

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
