package cc.ryanc.tinyimage.core;

import cc.ryanc.tinyimage.extension.CompressionRecord;
import cc.ryanc.tinyimage.provider.CompressionErrorCodes;
import cc.ryanc.tinyimage.provider.CompressionException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import run.halo.app.core.extension.attachment.Attachment;
import run.halo.app.extension.ReactiveExtensionClient;

@Slf4j
@Service
@RequiredArgsConstructor
public class AttachmentRestoreService {

    private static final int BATCH_CONCURRENCY = 4;

    private final ReactiveExtensionClient client;

    private final ExtensionUpdateHelper updateHelper;

    private final CompressionJobService jobService;

    private final AttachmentContentStore contentStore;

    private final CompressionRecordStore recordStore;

    private final OriginalBackupStore originalBackupStore;

    public Mono<TrashActionSummary> restoreRecords(List<String> recordNames) {
        return Flux.fromIterable(recordNames)
                .flatMapSequential(this::restoreOne, BATCH_CONCURRENCY)
                .collectList()
                .map(TrashActionSummary::fromOutcomes);
    }

    public Mono<TrashActionSummary> deleteBackups(List<String> recordNames) {
        return Flux.fromIterable(recordNames)
                .flatMapSequential(this::deleteOneBackup, BATCH_CONCURRENCY)
                .collectList()
                .map(TrashActionSummary::fromOutcomes);
    }

    public Mono<EmptyTrashSummary> emptyTrash() {
        return originalBackupStore
                .listBackups()
                .flatMap(diskSnapshot -> recordStore.listBackups().collectList().flatMap(records -> {
                    Set<String> referencedFileNames = ConcurrentHashMap.newKeySet();
                    for (var record : records) {
                        var backupFile = record.getSpec() == null
                                ? null
                                : record.getSpec().getBackupFileName();
                        if (StringUtils.hasText(backupFile)) {
                            referencedFileNames.add(backupFile);
                        }
                    }
                    Mono<long[]> clearReferenced = Flux.fromIterable(records)
                            .flatMap(this::clearRecordBackup, BATCH_CONCURRENCY)
                            .reduce(new long[] {0L, 0L}, (acc, freedBytes) -> {
                                acc[0]++;
                                acc[1] += freedBytes;
                                return acc;
                            });
                    List<OriginalBackupStore.StoredBackup> orphanCandidates = diskSnapshot.stream()
                            .filter(item -> !referencedFileNames.contains(item.fileName()))
                            .toList();
                    return clearReferenced.flatMap(acc -> Flux.fromIterable(orphanCandidates)
                            .flatMap(this::deleteOrphanBackupIfSafe, BATCH_CONCURRENCY)
                            .reduce(acc, (totals, freedBytes) -> {
                                totals[0]++;
                                totals[1] += freedBytes;
                                return totals;
                            })
                            .map(totals -> new EmptyTrashSummary(totals[0], totals[1])));
                }));
    }

    private Mono<Long> deleteOrphanBackupIfSafe(OriginalBackupStore.StoredBackup candidate) {
        var fileName = candidate.fileName();
        if (!StringUtils.hasText(fileName) || !fileName.endsWith(".orig")) {
            return Mono.empty();
        }
        var recordName = fileName.substring(0, fileName.length() - ".orig".length());
        return recordStore
                .find(recordName)
                .map(java.util.Optional::of)
                .defaultIfEmpty(java.util.Optional.empty())
                .flatMap(recordOpt -> {
                    if (recordOpt.isPresent()) {
                        var spec = recordOpt.get().getSpec();
                        if (spec != null) {
                            var status = spec.getStatus();
                            if (status == cc.ryanc.tinyimage.extension.CompressionStatus.QUEUED
                                    || status == cc.ryanc.tinyimage.extension.CompressionStatus.RUNNING) {
                                return Mono.empty();
                            }
                            if (StringUtils.hasText(spec.getBackupFileName())) {
                                return Mono.empty();
                            }
                            if (StringUtils.hasText(spec.getAttachmentName())
                                    && jobService.isAttachmentInFlight(spec.getAttachmentName())) {
                                return Mono.empty();
                            }
                        }
                    }
                    return originalBackupStore
                            .delete(fileName)
                            .doOnSuccess(ignored ->
                                    log.info("Removed orphaned recycle bin backup {} during emptyTrash", fileName))
                            .thenReturn(Math.max(0L, candidate.size()))
                            .onErrorResume(error -> {
                                log.warn("Failed to remove orphaned backup {}: {}", fileName, error.getMessage());
                                return Mono.empty();
                            });
                });
    }

    private Mono<Long> clearRecordBackup(CompressionRecord record) {
        var recordName =
                record.getMetadata() == null ? null : record.getMetadata().getName();
        var spec = record.getSpec();
        var backupFile = spec == null ? null : spec.getBackupFileName();
        if (!StringUtils.hasText(recordName) || !StringUtils.hasText(backupFile)) {
            return Mono.empty();
        }
        var attachmentName = spec.getAttachmentName();
        boolean acquired = false;
        if (StringUtils.hasText(attachmentName)) {
            if (!jobService.tryAcquireAttachment(attachmentName)) {
                log.debug(
                        "Skipping emptyTrash cleanup for record {} because attachment {} is currently in progress",
                        recordName,
                        attachmentName);
                return Mono.empty();
            }
            acquired = true;
        }
        final boolean releaseLock = acquired;
        var released = new AtomicBoolean(false);
        Runnable release = () -> {
            if (releaseLock && released.compareAndSet(false, true)) {
                jobService.releaseAttachment(attachmentName);
            }
        };
        long size = spec.getBackupSize() == null ? 0L : Math.max(0L, spec.getBackupSize());
        return originalBackupStore
                .delete(backupFile)
                .then(Mono.defer(() -> recordStore.clearBackup(recordName)))
                .thenReturn(size)
                .onErrorResume(error -> {
                    log.warn("Failed to clear backup {} for record {}: {}", backupFile, recordName, error.getMessage());
                    return Mono.empty();
                })
                .doOnTerminate(release)
                .doOnCancel(release);
    }

    private Mono<ItemOutcome> deleteOneBackup(String recordName) {
        return recordStore
                .find(recordName)
                .switchIfEmpty(Mono.just(new CompressionRecord()))
                .flatMap(record -> {
                    if (record.getMetadata() == null
                            || !StringUtils.hasText(record.getMetadata().getName())) {
                        return Mono.just(ItemOutcome.notFound());
                    }
                    var spec = record.getSpec();
                    var backupFile = spec == null ? null : spec.getBackupFileName();
                    if (!StringUtils.hasText(backupFile)) {
                        return Mono.just(ItemOutcome.skipped());
                    }
                    var attachmentName = spec.getAttachmentName();
                    boolean acquired = false;
                    if (StringUtils.hasText(attachmentName)) {
                        if (!jobService.tryAcquireAttachment(attachmentName)) {
                            return Mono.just(ItemOutcome.skipped());
                        }
                        acquired = true;
                    }
                    final boolean releaseLock = acquired;
                    var released = new AtomicBoolean(false);
                    Runnable release = () -> {
                        if (releaseLock && released.compareAndSet(false, true)) {
                            jobService.releaseAttachment(attachmentName);
                        }
                    };
                    long size = spec.getBackupSize() == null ? 0L : Math.max(0L, spec.getBackupSize());
                    return originalBackupStore
                            .delete(backupFile)
                            .then(Mono.defer(() -> recordStore.clearBackup(recordName)))
                            .thenReturn(ItemOutcome.succeeded(size))
                            .doOnTerminate(release)
                            .doOnCancel(release);
                })
                .onErrorResume(error -> {
                    log.warn("Failed to delete backup for record {}: {}", recordName, error.getMessage());
                    return Mono.just(ItemOutcome.failed(error.getMessage()));
                });
    }

    private Mono<ItemOutcome> restoreOne(String recordName) {
        return recordStore
                .find(recordName)
                .switchIfEmpty(Mono.just(new CompressionRecord()))
                .flatMap(record -> {
                    if (record.getMetadata() == null
                            || !StringUtils.hasText(record.getMetadata().getName())) {
                        return Mono.just(ItemOutcome.notFound());
                    }
                    var spec = record.getSpec();
                    if (spec == null
                            || !StringUtils.hasText(spec.getBackupFileName())
                            || !StringUtils.hasText(spec.getAttachmentName())) {
                        return Mono.just(ItemOutcome.skipped());
                    }
                    var attachmentName = spec.getAttachmentName();
                    var backupFileName = spec.getBackupFileName();
                    if (!jobService.tryAcquireAttachment(attachmentName)) {
                        return Mono.just(ItemOutcome.skipped());
                    }
                    var released = new AtomicBoolean(false);
                    Runnable release = () -> {
                        if (released.compareAndSet(false, true)) {
                            jobService.releaseAttachment(attachmentName);
                        }
                    };
                    return performRestore(recordName, attachmentName, backupFileName)
                            .doOnTerminate(release)
                            .doOnCancel(release);
                });
    }

    private Mono<ItemOutcome> performRestore(String recordName, String attachmentName, String backupFileName) {
        return originalBackupStore
                .resolveReadableBackup(backupFileName)
                .onErrorResume(
                        error -> error instanceof CompressionException ce
                                && CompressionErrorCodes.BACKUP_NOT_FOUND.equals(ce.getCode()),
                        error -> recordStore
                                .clearBackup(recordName)
                                .onErrorResume(ignored -> Mono.empty())
                                .then(Mono.error(error)))
                .flatMap(backupPath -> readFileSize(backupPath)
                        .flatMap(backupSize -> client.fetch(Attachment.class, attachmentName)
                                .switchIfEmpty(Mono.error(new CompressionException(
                                        CompressionErrorCodes.ATTACHMENT_NOT_FOUND,
                                        CompressionException.ErrorScope.ATTACHMENT,
                                        "原附件已不存在")))
                                .flatMap(attachment -> {
                                    if (!contentStore.supports(attachment)) {
                                        return Mono.error(new CompressionException(
                                                CompressionErrorCodes.STORAGE_UNSUPPORTED,
                                                CompressionException.ErrorScope.ATTACHMENT,
                                                "当前存储策略不支持恢复原图"));
                                    }
                                    return contentStore
                                            .resolveReadableFile(attachment)
                                            .flatMap(target -> contentStore
                                                    .createBackup(target)
                                                    .flatMap(rollbackCopy -> {
                                                        var replaced = new AtomicBoolean(false);
                                                        var committed = new AtomicBoolean(false);
                                                        var rolledBack = new AtomicBoolean(false);
                                                        var preserveRollbackCopy = new AtomicBoolean(false);
                                                        var commit = contentStore
                                                                .replaceFile(target, backupPath)
                                                                .doOnSuccess(ignored -> replaced.set(true))
                                                                .then(Mono.defer(() -> updateAttachmentRestored(
                                                                        attachmentName, target, backupSize)))
                                                                .doOnSuccess(ignored -> committed.set(true));
                                                        return commit.onErrorResume(error -> {
                                                                    if (replaced.get()
                                                                            && rolledBack.compareAndSet(false, true)) {
                                                                        return contentStore
                                                                                .restoreBackup(target, rollbackCopy)
                                                                                .onErrorResume(restoreError -> {
                                                                                    preserveRollbackCopy.set(true);
                                                                                    log.error(
                                                                                            "Failed to roll back attachment {} during restore; preserving rollback copy {}",
                                                                                            target,
                                                                                            rollbackCopy,
                                                                                            restoreError);
                                                                                    return Mono.empty();
                                                                                })
                                                                                .then(Mono.error(error));
                                                                    }
                                                                    return Mono.error(error);
                                                                })
                                                                .then(Mono.defer(() -> contentStore
                                                                        .invalidateDerivedAssets(target)
                                                                        .onErrorResume(ignored -> Mono.empty())))
                                                                .doOnTerminate(() -> {
                                                                    if (!preserveRollbackCopy.get()) {
                                                                        contentStore.deleteQuietly(rollbackCopy);
                                                                    }
                                                                })
                                                                .doOnCancel(() -> {
                                                                    if (replaced.get()
                                                                            && !committed.get()
                                                                            && rolledBack.compareAndSet(false, true)) {
                                                                        log.warn(
                                                                                "Restore for {} was cancelled after replacing file; rolling back",
                                                                                attachmentName);
                                                                        contentStore
                                                                                .restoreBackup(target, rollbackCopy)
                                                                                .onErrorResume(restoreError -> {
                                                                                    preserveRollbackCopy.set(true);
                                                                                    log.error(
                                                                                            "Failed to roll back cancelled restore for {}; preserving rollback copy {}",
                                                                                            target,
                                                                                            rollbackCopy,
                                                                                            restoreError);
                                                                                    return Mono.empty();
                                                                                })
                                                                                .doFinally(ignored -> {
                                                                                    if (!preserveRollbackCopy.get()) {
                                                                                        contentStore.deleteQuietly(
                                                                                                rollbackCopy);
                                                                                    }
                                                                                })
                                                                                .subscribe();
                                                                    } else if (!preserveRollbackCopy.get()) {
                                                                        contentStore.deleteQuietly(rollbackCopy);
                                                                    }
                                                                });
                                                    }));
                                })
                                .then(Mono.defer(() -> {
                                    var backupDeleted = new AtomicBoolean(false);
                                    return originalBackupStore
                                            .delete(backupFileName)
                                            .doOnSuccess(ignored -> backupDeleted.set(true))
                                            .onErrorResume(error -> {
                                                log.warn(
                                                        "Failed to remove consumed backup {} after restoring {}; keeping backup reference on record {}: {}",
                                                        backupFileName,
                                                        attachmentName,
                                                        recordName,
                                                        error.getMessage(),
                                                        error);
                                                return Mono.empty();
                                            })
                                            .then(Mono.defer(() -> {
                                                var restoredAt = Instant.now();
                                                Mono<CompressionRecord> updateRecord = backupDeleted.get()
                                                        ? recordStore.markRestored(recordName, restoredAt)
                                                        : recordStore.markRestoredKeepingBackup(recordName, restoredAt);
                                                return updateRecord.onErrorResume(error -> {
                                                    log.warn(
                                                            "Attachment {} was restored from recycle bin but record {} could not be updated; startup reconciliation will sync it: {}",
                                                            attachmentName,
                                                            recordName,
                                                            error.getMessage(),
                                                            error);
                                                    return Mono.empty();
                                                });
                                            }));
                                }))
                                .doOnSuccess(ignored -> {
                                    jobService.invalidateLibraryCoverageCache();
                                    log.info(
                                            "Restored original image for attachment {} (record={}, restoredSize={} bytes)",
                                            attachmentName,
                                            recordName,
                                            backupSize);
                                })
                                .thenReturn(ItemOutcome.succeeded(backupSize))))
                .onErrorResume(error -> {
                    if (error instanceof CompressionException ce
                            && CompressionErrorCodes.ATTACHMENT_NOT_FOUND.equals(ce.getCode())) {
                        return Mono.just(ItemOutcome.notFound());
                    }
                    log.warn(
                            "Failed to restore original image for record {} (attachment={}): {}",
                            recordName,
                            attachmentName,
                            error.getMessage(),
                            error);
                    return Mono.just(ItemOutcome.failed(error.getMessage()));
                });
    }

    private Mono<Attachment> updateAttachmentRestored(String attachmentName, Path expectedPath, long restoredSize) {
        return updateHelper
                .updateWithRetry(
                        Attachment.class,
                        attachmentName,
                        latest -> contentStore.resolveReadableFile(latest).flatMap(latestPath -> {
                            if (!latestPath.equals(expectedPath)) {
                                return Mono.error(new CompressionException(
                                        CompressionErrorCodes.ATTACHMENT_CHANGED,
                                        CompressionException.ErrorScope.ATTACHMENT,
                                        "恢复期间附件路径已发生变化"));
                            }
                            if (latest.getSpec() == null) {
                                latest.setSpec(new Attachment.AttachmentSpec());
                            }
                            latest.getSpec().setSize(restoredSize);
                            AttachmentMetadata.markRestored(latest);
                            return Mono.just(latest);
                        }))
                .switchIfEmpty(Mono.error(new CompressionException(
                        CompressionErrorCodes.ATTACHMENT_NOT_FOUND,
                        CompressionException.ErrorScope.ATTACHMENT,
                        "原附件已不存在")));
    }

    private Mono<Long> readFileSize(Path path) {
        return Mono.fromCallable(() -> {
                    try {
                        return Files.size(path);
                    } catch (IOException error) {
                        throw new CompressionException(
                                CompressionErrorCodes.FILE_IO,
                                CompressionException.ErrorScope.ATTACHMENT,
                                "无法读取原图备份文件",
                                error);
                    }
                })
                .subscribeOn(Schedulers.boundedElastic());
    }

    public record EmptyTrashSummary(long deletedCount, long freedBytes) {}

    public record TrashActionSummary(
            int total, int succeeded, int skipped, int notFound, int failed, long bytes, String lastError) {

        static TrashActionSummary fromOutcomes(List<ItemOutcome> outcomes) {
            int succeeded = 0;
            int skipped = 0;
            int notFound = 0;
            int failed = 0;
            long bytes = 0;
            String lastError = null;
            for (var outcome : outcomes) {
                switch (outcome.status()) {
                    case SUCCEEDED -> {
                        succeeded++;
                        bytes += outcome.bytes();
                    }
                    case SKIPPED -> skipped++;
                    case NOT_FOUND -> notFound++;
                    case FAILED -> {
                        failed++;
                        if (StringUtils.hasText(outcome.errorMessage())) {
                            lastError = outcome.errorMessage();
                        }
                    }
                }
            }
            return new TrashActionSummary(outcomes.size(), succeeded, skipped, notFound, failed, bytes, lastError);
        }
    }

    private record ItemOutcome(Status status, long bytes, String errorMessage) {
        static ItemOutcome succeeded(long bytes) {
            return new ItemOutcome(Status.SUCCEEDED, bytes, null);
        }

        static ItemOutcome skipped() {
            return new ItemOutcome(Status.SKIPPED, 0, null);
        }

        static ItemOutcome notFound() {
            return new ItemOutcome(Status.NOT_FOUND, 0, null);
        }

        static ItemOutcome failed(String errorMessage) {
            return new ItemOutcome(Status.FAILED, 0, errorMessage);
        }

        enum Status {
            SUCCEEDED,
            SKIPPED,
            NOT_FOUND,
            FAILED
        }
    }
}
