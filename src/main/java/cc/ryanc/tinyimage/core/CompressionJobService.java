package cc.ryanc.tinyimage.core;

import cc.ryanc.tinyimage.config.ConfigurationStatus;
import cc.ryanc.tinyimage.config.TinyImageSettings;
import cc.ryanc.tinyimage.config.TinyImageSettingsService;
import cc.ryanc.tinyimage.extension.CompressionRecord;
import cc.ryanc.tinyimage.extension.CompressionStatus;
import cc.ryanc.tinyimage.provider.CompressionErrorCodes;
import cc.ryanc.tinyimage.provider.CompressionException;
import cc.ryanc.tinyimage.provider.CompressionProvider;
import cc.ryanc.tinyimage.provider.CompressionProviderRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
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

    private final ReactiveExtensionClient client;

    private final TinyImageSettingsService settingsService;

    private final CompressionProviderRegistry providerRegistry;

    private final LocalAttachmentStore localStore;

    private final CompressionRecordStore recordStore;

    private final AttachmentCompressionService compressionService;

    private final Queue<QueuedJob> queue = new ConcurrentLinkedQueue<>();

    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();

    private final Set<Disposable.Swap> activeDisposables = ConcurrentHashMap.newKeySet();

    private final AtomicInteger running = new AtomicInteger();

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
                if (!context.status().isReady()) {
                    return Mono.just(EnqueueSummary.single(EnqueueOutcome.NOT_CONFIGURED));
                }
                return enqueueOne(attachment, EnqueueMode.AUTO, context.settings(), context.provider())
                        .map(EnqueueSummary::single);
            });
        });
    }

    public Mono<EnqueueSummary> enqueueNames(List<String> attachmentNames) {
        return requireReadyContext()
                .flatMap(context -> Flux.fromIterable(attachmentNames)
                        .flatMapSequential(
                                name -> client.fetch(Attachment.class, name)
                                        .flatMap(attachment -> enqueueOne(
                                                attachment, EnqueueMode.MANUAL, context.settings(), context.provider()))
                                        .switchIfEmpty(Mono.just(EnqueueOutcome.NOT_FOUND)),
                                BATCH_ENQUEUE_CONCURRENCY)
                        .collectList()
                        .map(EnqueueSummary::fromOutcomes));
    }

    public Mono<EnqueueSummary> enqueueAllUnprocessed() {
        return requireReadyContext()
                .flatMap(context -> client.listAll(Attachment.class, new ListOptions(), Sort.unsorted())
                        .filter(attachment -> shouldIncludeInScan(attachment, context.provider()))
                        .flatMapSequential(
                                attachment -> enqueueOne(
                                        attachment, EnqueueMode.SCAN, context.settings(), context.provider()),
                                BATCH_ENQUEUE_CONCURRENCY)
                        .collectList()
                        .map(EnqueueSummary::fromOutcomes));
    }

    public Mono<Resolution> resolveConfiguration() {
        return settingsService.getSettings().flatMap(settings -> {
            applySettings(settings);
            return resolveContext(settings);
        });
    }

    public void start() {
        enabled = true;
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
    }

    private Mono<Resolution> requireReadyContext() {
        return resolveConfiguration().flatMap(context -> {
            if (context.provider() != null && context.status().isReady()) {
                return Mono.just(context);
            }
            var status = context.provider() == null ? ConfigurationStatus.PROVIDER_UNAVAILABLE : context.status();
            return Mono.error(new CompressionException(
                    status.getCode(),
                    CompressionException.ErrorScope.JOB,
                    TinyImageSettingsService.messageFor(status)));
        });
    }

    private Mono<Resolution> resolveContext(TinyImageSettings settings) {
        var provider = providerRegistry.find(settings.getProvider()).orElse(null);
        if (provider == null) {
            return Mono.just(new Resolution(settings, null, ConfigurationStatus.PROVIDER_UNAVAILABLE));
        }
        return settingsService
                .checkSecretConfiguration(settings)
                .map(status -> new Resolution(settings, provider, status));
    }

    private Mono<EnqueueOutcome> enqueueOne(
            Attachment attachment,
            EnqueueMode mode,
            TinyImageSettings settings,
            @Nullable CompressionProvider provider) {
        if (!enabled) {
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
        if (!localStore.isLocal(attachment)) {
            return Mono.just(EnqueueOutcome.STORAGE_UNSUPPORTED);
        }
        var attachmentName = attachment.getMetadata().getName();
        var providerId = provider.id();
        var key = jobKey(attachmentName);
        if (!inFlight.add(key)) {
            return Mono.just(EnqueueOutcome.IN_PROGRESS);
        }
        var knownSize =
                attachment.getSpec() == null ? null : attachment.getSpec().getSize();
        return recordStore
                .markQueued(attachment, providerId, knownSize)
                .doFinally(signal -> {
                    if (signal == SignalType.ON_ERROR || signal == SignalType.CANCEL) {
                        inFlight.remove(key);
                    }
                })
                .map(record -> {
                    var recordName = record.getMetadata().getName();
                    queue.offer(new QueuedJob(key, recordName, attachmentName, providerId));
                    pump();
                    return EnqueueOutcome.QUEUED;
                });
    }

    private boolean shouldIncludeInScan(Attachment attachment, CompressionProvider provider) {
        var status = AttachmentMetadata.normalizeStatus(AttachmentMetadata.status(attachment));
        if (AttachmentMetadata.STATUS_COMPRESSED.equals(status) || AttachmentMetadata.STATUS_SKIPPED.equals(status)) {
            return false;
        }
        var mediaType =
                attachment.getSpec() == null ? null : attachment.getSpec().getMediaType();
        return provider.supports(mediaType) && localStore.isLocal(attachment);
    }

    private Mono<Void> recoverInterrupted() {
        return settingsService
                .getSettings()
                .doOnNext(this::applySettings)
                .flatMapMany(settings -> recordStore
                        .listAll()
                        .filter(record -> record.getSpec() != null
                                && (record.getSpec().getStatus() == CompressionStatus.QUEUED
                                        || record.getSpec().getStatus() == CompressionStatus.RUNNING)))
                .concatMap(this::resumeRecord)
                .then();
    }

    private Mono<Void> resumeRecord(CompressionRecord record) {
        var spec = record.getSpec();
        var attachmentsName = spec.getAttachmentName();
        var providerId = StringUtils.hasText(spec.getProvider()) ? spec.getProvider() : "tinypng";
        if (!StringUtils.hasText(attachmentsName)) {
            return recordStore
                    .markFailed(record.getMetadata().getName(), CompressionErrorCodes.ATTACHMENT_NOT_FOUND, "附件不存在")
                    .then();
        }
        if (providerRegistry.find(providerId).isEmpty()) {
            return recordStore
                    .markFailed(record.getMetadata().getName(), CompressionErrorCodes.PROVIDER_UNAVAILABLE, "压缩平台不可用")
                    .then();
        }
        var key = jobKey(attachmentsName);
        if (!inFlight.add(key)) {
            return Mono.empty();
        }
        var recordName = record.getMetadata().getName();
        return client.fetch(Attachment.class, attachmentsName)
                .switchIfEmpty(Mono.defer(() -> recordStore
                        .markFailed(recordName, CompressionErrorCodes.ATTACHMENT_NOT_FOUND, "附件不存在")
                        .doFinally(signal -> inFlight.remove(key))
                        .then(Mono.empty())))
                .flatMap(attachment -> recordStore.requeueForRecovery(recordName))
                .doOnNext(ignored -> {
                    queue.offer(new QueuedJob(key, recordName, attachmentsName, providerId));
                    pump();
                })
                .then();
    }

    private void pump() {
        synchronized (pumpLock) {
            while (enabled && running.get() < maxConcurrency) {
                var job = queue.poll();
                if (job == null) {
                    return;
                }
                running.incrementAndGet();
                var swap = Disposables.swap();
                activeDisposables.add(swap);
                swap.update(compressionService
                        .process(job.recordName(), job.attachmentName(), job.providerId())
                        .doFinally(signal -> {
                            running.decrementAndGet();
                            inFlight.remove(job.key());
                            activeDisposables.remove(swap);
                            if (enabled) {
                                pump();
                            }
                        })
                        .subscribe(
                                ignored -> {},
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

    private void applySettings(TinyImageSettings settings) {
        maxConcurrency = Math.max(1, Math.min(settings.getMaxConcurrency(), 4));
    }

    private static String jobKey(String attachmentName) {
        return attachmentName;
    }

    public record Resolution(
            TinyImageSettings settings, @Nullable CompressionProvider provider, ConfigurationStatus status) {}

    private record QueuedJob(String key, String recordName, String attachmentName, String providerId) {}
}
