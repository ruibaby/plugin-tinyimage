package cc.ryanc.tinyimage.core;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import reactor.core.Disposable;
import reactor.core.Disposables;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.attachment.Attachment;
import run.halo.app.extension.Extension;
import run.halo.app.extension.GroupVersionKind;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.extension.Watcher;

@Slf4j
@Component
public class AttachmentAutoCompressionTrigger implements Watcher {

    private static final GroupVersionKind ATTACHMENT_GVK = GroupVersionKind.fromExtension(Attachment.class);

    private static final Duration DEFAULT_SETTLE_DELAY = Duration.ofMillis(500);

    private final ReactiveExtensionClient client;

    private final CompressionJobService jobService;

    private final AttachmentContentStore contentStore;

    private final CompressionRecordStore recordStore;

    private final OriginalBackupStore originalBackupStore;

    private final Duration settleDelay;

    private final Set<Disposable.Swap> activeDisposables = ConcurrentHashMap.newKeySet();

    private volatile boolean disposed;

    private Runnable disposeHook;

    @Autowired
    public AttachmentAutoCompressionTrigger(
            ReactiveExtensionClient client,
            CompressionJobService jobService,
            AttachmentContentStore contentStore,
            CompressionRecordStore recordStore,
            OriginalBackupStore originalBackupStore) {
        this(client, jobService, contentStore, recordStore, originalBackupStore, DEFAULT_SETTLE_DELAY);
    }

    AttachmentAutoCompressionTrigger(
            ReactiveExtensionClient client,
            CompressionJobService jobService,
            AttachmentContentStore contentStore,
            CompressionRecordStore recordStore,
            OriginalBackupStore originalBackupStore,
            Duration settleDelay) {
        this.client = client;
        this.jobService = jobService;
        this.contentStore = contentStore;
        this.recordStore = recordStore;
        this.originalBackupStore = originalBackupStore;
        this.settleDelay = settleDelay;
    }

    public void start() {
        disposed = false;
        client.watch(this);
        log.info("TinyImage attachment watcher registered");
    }

    public void stop() {
        dispose();
        log.info("TinyImage attachment watcher stopped");
    }

    @Override
    public void onAdd(Extension extension) {
        if (disposed || !(extension instanceof Attachment attachment)) {
            return;
        }
        if (extension.groupVersionKind() == null || !ATTACHMENT_GVK.equals(extension.groupVersionKind())) {
            return;
        }
        jobService.invalidateLibraryCoverageCache();
        if (!isAutoCompressibleCandidate(attachment)) {
            return;
        }
        var name = attachmentName(attachment);
        var pipeline = (settleDelay.isZero() || settleDelay.isNegative()
                        ? Mono.just(attachment)
                        : Mono.delay(settleDelay).then(client.fetch(Attachment.class, name)))
                .flatMap(jobService::enqueueAuto);
        trackSubscription(
                pipeline,
                error -> log.warn(
                        "Failed to enqueue automatic compression for attachment {}: {}", name, error.getMessage()));
    }

    @Override
    public void onDelete(Extension extension) {
        if (disposed || !(extension instanceof Attachment attachment)) {
            return;
        }
        if (extension.groupVersionKind() == null || !ATTACHMENT_GVK.equals(extension.groupVersionKind())) {
            return;
        }
        jobService.invalidateLibraryCoverageCache();
        var name = attachmentName(attachment);
        if (!StringUtils.hasText(name)) {
            return;
        }
        var cleanup = Mono.defer(() -> {
                    boolean acquired = jobService.tryAcquireAttachment(name);
                    if (!acquired) {
                        return Mono.error(new IllegalStateException("Attachment " + name + " is currently in flight"));
                    }
                    var released = new java.util.concurrent.atomic.AtomicBoolean(false);
                    Runnable release = () -> {
                        if (released.compareAndSet(false, true)) {
                            jobService.releaseAttachment(name);
                        }
                    };
                    return deleteRecordsAndBackups(name).doOnTerminate(release).doOnCancel(release);
                })
                .retryWhen(reactor.util.retry.Retry.backoff(30, Duration.ofMillis(500))
                        .maxBackoff(Duration.ofSeconds(10))
                        .filter(IllegalStateException.class::isInstance));
        trackSubscription(
                cleanup,
                error -> log.warn(
                        "Failed to clean up compression records for deleted attachment {} (deferred to later cleanup): {}",
                        name,
                        error.getMessage()));
    }

    private Mono<Void> deleteRecordsAndBackups(String attachmentName) {
        return recordStore
                .listByAttachmentName(attachmentName)
                .flatMap(record -> {
                    var recordName = record.getMetadata() == null
                            ? null
                            : record.getMetadata().getName();
                    var backupFile =
                            record.getSpec() == null ? null : record.getSpec().getBackupFileName();
                    Mono<Void> deleteBackup =
                            StringUtils.hasText(backupFile) ? originalBackupStore.delete(backupFile) : Mono.empty();
                    return deleteBackup
                            .then(Mono.defer(() -> recordStore.deleteByName(recordName)))
                            .onErrorResume(error -> {
                                log.warn(
                                        "Keeping compression record {} for deleted attachment {} because backup file {} could not be deleted: {}",
                                        recordName,
                                        attachmentName,
                                        backupFile,
                                        error.getMessage());
                                return Mono.empty();
                            });
                })
                .then();
    }

    @Override
    public void registerDisposeHook(Runnable dispose) {
        this.disposeHook = dispose;
    }

    @Override
    public void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        for (var disposable : new ArrayList<>(activeDisposables)) {
            disposable.dispose();
        }
        activeDisposables.clear();
        if (disposeHook != null) {
            disposeHook.run();
        }
    }

    @Override
    public boolean isDisposed() {
        return disposed;
    }

    private boolean isAutoCompressibleCandidate(Attachment attachment) {
        if (attachment.getSpec() == null
                || !StringUtils.hasText(attachment.getSpec().getMediaType())) {
            return false;
        }
        if (!contentStore.supports(attachment)) {
            return false;
        }
        return !StringUtils.hasText(AttachmentMetadata.status(attachment));
    }

    private void trackSubscription(Mono<?> mono, java.util.function.Consumer<Throwable> onError) {
        var swap = Disposables.swap();
        activeDisposables.add(swap);
        swap.update(mono.doFinally(signal -> activeDisposables.remove(swap)).subscribe(ignored -> {}, onError));
        if (swap.isDisposed()) {
            activeDisposables.remove(swap);
        }
        if (disposed) {
            swap.dispose();
        }
    }

    private static String attachmentName(Attachment attachment) {
        return attachment.getMetadata() == null ? "" : attachment.getMetadata().getName();
    }
}
