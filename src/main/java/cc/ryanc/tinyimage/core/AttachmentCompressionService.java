package cc.ryanc.tinyimage.core;

import cc.ryanc.tinyimage.provider.CompressionErrorCodes;
import cc.ryanc.tinyimage.provider.CompressionException;
import cc.ryanc.tinyimage.provider.CompressionOptions;
import cc.ryanc.tinyimage.provider.CompressionProvider;
import cc.ryanc.tinyimage.provider.CompressionProviderRegistry;
import cc.ryanc.tinyimage.provider.CompressionRequest;
import cc.ryanc.tinyimage.provider.CompressionResult;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import run.halo.app.core.extension.attachment.Attachment;
import run.halo.app.extension.ReactiveExtensionClient;

@Slf4j
@Service
@RequiredArgsConstructor
public class AttachmentCompressionService {

    private final ReactiveExtensionClient client;

    private final ExtensionUpdateHelper updateHelper;

    private final CompressionProviderRegistry providerRegistry;

    private final CompressionRecordStore recordStore;

    private final AttachmentContentStore contentStore;

    private final OriginalBackupStore originalBackupStore;

    public Mono<ProcessOutcome> process(String recordName, String attachmentName, String providerId) {
        return process(recordName, attachmentName, providerId, CompressionOptions.defaults(), true, false);
    }

    public Mono<ProcessOutcome> process(
            String recordName,
            String attachmentName,
            String providerId,
            CompressionOptions options,
            boolean willRetryOnRateLimit) {
        return process(recordName, attachmentName, providerId, options, true, willRetryOnRateLimit);
    }

    public Mono<ProcessOutcome> process(
            String recordName,
            String attachmentName,
            String providerId,
            CompressionOptions options,
            boolean backupOriginal,
            boolean willRetryOnRateLimit) {
        var startedAt = Instant.now();
        return recordStore
                .markRunning(recordName, startedAt)
                .switchIfEmpty(Mono.error(new CompressionException(
                        CompressionErrorCodes.UNKNOWN, CompressionException.ErrorScope.JOB, "压缩记录不存在")))
                .flatMap(ignored -> client.fetch(Attachment.class, attachmentName)
                        .switchIfEmpty(Mono.error(new CompressionException(
                                CompressionErrorCodes.ATTACHMENT_NOT_FOUND,
                                CompressionException.ErrorScope.ATTACHMENT,
                                "附件不存在")))
                        .flatMap(attachment -> processAttachment(
                                recordName, attachment, providerId, options, backupOriginal, startedAt)))
                .thenReturn(ProcessOutcome.completed())
                .onErrorResume(
                        error -> handleFailure(recordName, attachmentName, providerId, error, willRetryOnRateLimit));
    }

    private Mono<Void> processAttachment(
            String recordName,
            Attachment attachment,
            String providerId,
            CompressionOptions options,
            boolean backupOriginal,
            Instant startedAt) {
        var attachmentName = attachment.getMetadata().getName();
        var status = AttachmentMetadata.normalizeStatus(AttachmentMetadata.status(attachment));
        if (AttachmentMetadata.STATUS_COMPRESSED.equals(status)) {
            return originalBackupStore
                    .inspectForRecord(recordName)
                    .map(java.util.Optional::of)
                    .defaultIfEmpty(java.util.Optional.empty())
                    .flatMap(existingBackup -> existingBackup.isPresent()
                            ? recordStore.markCompressedFromAttachment(
                                    recordName, providerId, attachment, existingBackup.get())
                            : recordStore.markCompressedFromAttachment(recordName, providerId, attachment))
                    .then();
        }
        if (AttachmentMetadata.STATUS_SKIPPED.equals(status)) {
            var size = attachment.getSpec() == null || attachment.getSpec().getSize() == null
                    ? 0L
                    : attachment.getSpec().getSize();
            var now = Instant.now();
            return recordStore
                    .markSkipped(
                            recordName,
                            new CompressionRecordStore.SkippedRecordUpdate(
                                    providerId, size, size, null, null, null, null, null, null, startedAt, now))
                    .then();
        }
        var provider = providerRegistry
                .find(providerId)
                .orElseThrow(() -> new CompressionException(
                        CompressionErrorCodes.PROVIDER_UNAVAILABLE,
                        CompressionException.ErrorScope.JOB,
                        "当前配置的压缩平台不可用"));
        var mediaType =
                attachment.getSpec() == null ? null : attachment.getSpec().getMediaType();
        if (!provider.supports(mediaType)) {
            throw new CompressionException(
                    CompressionErrorCodes.UNSUPPORTED_MEDIA_TYPE,
                    CompressionException.ErrorScope.ATTACHMENT,
                    "当前平台不支持该图片格式");
        }
        if (!contentStore.supports(attachment)) {
            throw new CompressionException(
                    CompressionErrorCodes.STORAGE_UNSUPPORTED,
                    CompressionException.ErrorScope.ATTACHMENT,
                    "当前存储策略不支持直接压缩");
        }
        var normalizedMediaType = CompressionProvider.normalizeMediaType(mediaType);
        var fileName = attachment.getSpec() == null
                ? attachmentName
                : attachment.getSpec().getDisplayName();
        return contentStore
                .resolveReadableFile(attachment)
                .flatMap(sourceFile -> recoverPreExistingBackupIfNeeded(recordName, sourceFile)
                        .then(Mono.defer(() -> readFileSize(sourceFile)))
                        .flatMap(originalSize -> {
                            validateOriginalSize(provider, originalSize);
                            log.info(
                                    "Starting compression for attachment {} (record={}, provider={}, mediaType={}, size={} bytes)",
                                    attachmentName,
                                    recordName,
                                    providerId,
                                    normalizedMediaType,
                                    originalSize);
                            var request = new CompressionRequest(
                                    attachmentName,
                                    fileName == null ? attachmentName : fileName,
                                    normalizedMediaType,
                                    sourceFile,
                                    originalSize,
                                    options == null ? CompressionOptions.defaults() : options);
                            return provider.compress(request)
                                    .flatMap(result -> handleResult(
                                            recordName,
                                            attachmentName,
                                            providerId,
                                            sourceFile,
                                            originalSize,
                                            result,
                                            backupOriginal,
                                            startedAt));
                        }));
    }

    private Mono<Void> recoverPreExistingBackupIfNeeded(String recordName, Path sourceFile) {
        return originalBackupStore
                .inspectForRecord(recordName)
                .flatMap(existing -> {
                    log.warn(
                            "Found pre-existing recycle bin backup {} for uncommitted record {}; restoring original file before retrying compression",
                            existing.fileName(),
                            recordName);
                    return originalBackupStore
                            .resolveReadableBackup(existing.fileName())
                            .flatMap(backupPath -> contentStore.replaceFile(sourceFile, backupPath))
                            .then(Mono.defer(() -> contentStore
                                    .invalidateDerivedAssets(sourceFile)
                                    .onErrorResume(ignored -> Mono.empty())));
                })
                .then();
    }

    private Mono<Void> handleResult(
            String recordName,
            String attachmentName,
            String providerId,
            Path sourceFile,
            long originalSize,
            CompressionResult result,
            boolean backupOriginal,
            Instant startedAt) {
        var compressedFile = result.compressedFile();
        return Mono.using(
                () -> java.util.Optional.ofNullable(compressedFile),
                ignored -> {
                    if (!result.improved()) {
                        return handleSkipped(recordName, attachmentName, providerId, originalSize, result, startedAt);
                    }
                    return handleCompressed(
                            recordName,
                            attachmentName,
                            providerId,
                            sourceFile,
                            originalSize,
                            result,
                            backupOriginal,
                            startedAt);
                },
                fileOpt -> fileOpt.ifPresent(contentStore::deleteQuietly),
                true);
    }

    private Mono<Void> handleSkipped(
            String recordName,
            String attachmentName,
            String providerId,
            long originalSize,
            CompressionResult result,
            Instant startedAt) {
        var finishedAt = Instant.now();
        var outputSize = result.compressedSize() > 0 ? result.compressedSize() : originalSize;
        return annotateSkipped(attachmentName, providerId, originalSize, outputSize, finishedAt)
                .onErrorResume(error -> {
                    log.warn("Failed to write skipped metadata for attachment {}", attachmentName);
                    return Mono.empty();
                })
                .then(Mono.defer(() -> recordStore
                        .markSkipped(
                                recordName,
                                new CompressionRecordStore.SkippedRecordUpdate(
                                        providerId,
                                        originalSize,
                                        outputSize,
                                        result.originalWidth(),
                                        result.originalHeight(),
                                        result.compressedWidth(),
                                        result.compressedHeight(),
                                        result.usageCount(),
                                        result.usageMonth(),
                                        startedAt,
                                        finishedAt))
                        .onErrorResume(error -> {
                            log.warn("Failed to update skipped record for attachment {}", attachmentName, error);
                            return Mono.empty();
                        })))
                .doOnSuccess(ignored -> log.info(
                        "Skipped compression for attachment {} via {}: output {} bytes >= original {} bytes",
                        attachmentName,
                        providerId,
                        outputSize,
                        originalSize))
                .then();
    }

    private Mono<Void> handleCompressed(
            String recordName,
            String attachmentName,
            String providerId,
            Path sourceFile,
            long originalSize,
            CompressionResult result,
            boolean backupOriginal,
            Instant startedAt) {
        var finishedAt = Instant.now();
        var compressedSize = result.compressedSize();
        return verifyUnchanged(sourceFile, originalSize)
                .then(contentStore.createBackup(sourceFile))
                .flatMap(backup -> {
                    var innerOwned = new AtomicBoolean(false);
                    Mono<java.util.Optional<OriginalBackupStore.StoredBackup>> stashMono = backupOriginal
                            ? originalBackupStore.save(recordName, backup).map(java.util.Optional::of)
                            : Mono.just(java.util.Optional.empty());
                    return stashMono
                            .flatMap(storedBackupOpt -> {
                                innerOwned.set(true);
                                var storedBackup = storedBackupOpt.orElse(null);
                                var replaced = new AtomicBoolean(false);
                                var committed = new AtomicBoolean(false);
                                var rolledBack = new AtomicBoolean(false);
                                var preserveTempBackup = new AtomicBoolean(false);
                                var commit = contentStore
                                        .replaceFile(sourceFile, result.compressedFile())
                                        .doOnSuccess(ignored -> replaced.set(true))
                                        .then(Mono.defer(() -> updateAttachmentCompressed(
                                                attachmentName,
                                                providerId,
                                                sourceFile,
                                                originalSize,
                                                compressedSize,
                                                finishedAt,
                                                result.resized())))
                                        .doOnSuccess(ignored -> committed.set(true));
                                return commit.onErrorResume(error -> {
                                            if (rolledBack.compareAndSet(false, true)) {
                                                return rollbackCompression(
                                                                sourceFile,
                                                                backup,
                                                                storedBackup,
                                                                replaced.get(),
                                                                preserveTempBackup)
                                                        .then(Mono.error(error));
                                            }
                                            return Mono.error(error);
                                        })
                                        .then(Mono.defer(() -> contentStore
                                                .invalidateDerivedAssets(sourceFile)
                                                .onErrorResume(ignored -> Mono.empty())))
                                        .thenReturn(storedBackupOpt)
                                        .doOnTerminate(() -> {
                                            if (!preserveTempBackup.get()) {
                                                contentStore.deleteQuietly(backup);
                                            }
                                        })
                                        .doOnCancel(() -> {
                                            if (replaced.get()
                                                    && !committed.get()
                                                    && rolledBack.compareAndSet(false, true)) {
                                                log.warn(
                                                        "Compression for {} was cancelled after replacing file; rolling back",
                                                        attachmentName);
                                                rollbackCompression(
                                                                sourceFile,
                                                                backup,
                                                                storedBackup,
                                                                true,
                                                                preserveTempBackup)
                                                        .doFinally(ignored -> {
                                                            if (!preserveTempBackup.get()) {
                                                                contentStore.deleteQuietly(backup);
                                                            }
                                                        })
                                                        .subscribe();
                                            } else if (!preserveTempBackup.get()) {
                                                contentStore.deleteQuietly(backup);
                                            }
                                        });
                            })
                            .doOnError(ignored -> {
                                if (!innerOwned.get()) {
                                    contentStore.deleteQuietly(backup);
                                }
                            })
                            .doOnCancel(() -> {
                                if (!innerOwned.get()) {
                                    contentStore.deleteQuietly(backup);
                                }
                            });
                })
                .flatMap(storedBackupOpt -> recordStore
                        .markCompressed(
                                recordName,
                                new CompressionRecordStore.CompressedRecordUpdate(
                                        providerId,
                                        originalSize,
                                        compressedSize,
                                        result.originalWidth(),
                                        result.originalHeight(),
                                        result.compressedWidth(),
                                        result.compressedHeight(),
                                        result.resized(),
                                        result.usageCount(),
                                        result.usageMonth(),
                                        startedAt,
                                        finishedAt,
                                        storedBackupOpt.orElse(null)))
                        .onErrorResume(error -> {
                            log.warn(
                                    "Attachment {} was compressed but its record could not be updated; startup recovery will reconcile it",
                                    attachmentName,
                                    error);
                            return Mono.empty();
                        }))
                .doOnSuccess(ignored -> log.info(
                        "Compressed attachment {} via {}: {} -> {} bytes (saved {} bytes, resized={}, duration={}ms)",
                        attachmentName,
                        providerId,
                        originalSize,
                        compressedSize,
                        Math.max(0L, originalSize - compressedSize),
                        result.resized(),
                        Math.max(0L, finishedAt.toEpochMilli() - startedAt.toEpochMilli())))
                .then();
    }

    private Mono<Void> rollbackCompression(
            Path sourceFile,
            Path backup,
            OriginalBackupStore.@Nullable StoredBackup storedBackup,
            boolean fileWasReplaced,
            AtomicBoolean preserveTempBackup) {
        Mono<Boolean> restoreStep = fileWasReplaced
                ? contentStore
                        .restoreBackup(sourceFile, backup)
                        .thenReturn(true)
                        .onErrorResume(restoreError -> {
                            preserveTempBackup.set(true);
                            log.error(
                                    "Failed to roll back attachment file {} after compression failure; preserving temp backup {} and recycle bin backup {}",
                                    sourceFile,
                                    backup,
                                    storedBackup == null ? "none" : storedBackup.fileName(),
                                    restoreError);
                            return Mono.just(false);
                        })
                : Mono.just(true);
        return restoreStep
                .flatMap(restored -> {
                    if (!restored || storedBackup == null || !storedBackup.newlyCreated()) {
                        return Mono.empty();
                    }
                    return originalBackupStore.delete(storedBackup.fileName()).onErrorResume(deleteError -> {
                        log.warn(
                                "Failed to delete newly created backup {} after rollback: {}",
                                storedBackup.fileName(),
                                deleteError.getMessage());
                        return Mono.empty();
                    });
                })
                .then();
    }

    private Mono<Void> verifyUnchanged(Path sourceFile, long expectedSize) {
        return readFileSize(sourceFile).flatMap(currentSize -> {
            if (currentSize != expectedSize) {
                return Mono.error(new CompressionException(
                        CompressionErrorCodes.ATTACHMENT_CHANGED,
                        CompressionException.ErrorScope.ATTACHMENT,
                        "压缩期间附件文件已发生变化"));
            }
            return Mono.empty();
        });
    }

    private Mono<Attachment> updateAttachmentCompressed(
            String attachmentName,
            String providerId,
            Path expectedPath,
            long originalSize,
            long compressedSize,
            Instant compressedAt,
            boolean resized) {
        return updateHelper
                .updateWithRetry(
                        Attachment.class,
                        attachmentName,
                        latest -> contentStore.resolveReadableFile(latest).flatMap(latestPath -> {
                            if (!latestPath.equals(expectedPath)) {
                                return Mono.error(new CompressionException(
                                        CompressionErrorCodes.ATTACHMENT_CHANGED,
                                        CompressionException.ErrorScope.ATTACHMENT,
                                        "压缩期间附件路径已发生变化"));
                            }
                            if (latest.getSpec() == null) {
                                latest.setSpec(new Attachment.AttachmentSpec());
                            }
                            AttachmentMetadata.markCompressed(
                                    latest, providerId, originalSize, compressedSize, compressedAt, resized);
                            latest.getSpec().setSize(compressedSize);
                            return Mono.just(latest);
                        }))
                .switchIfEmpty(Mono.error(new CompressionException(
                        CompressionErrorCodes.ATTACHMENT_NOT_FOUND,
                        CompressionException.ErrorScope.ATTACHMENT,
                        "附件不存在")))
                .onErrorMap(
                        error -> !(error instanceof CompressionException),
                        error -> new CompressionException(
                                CompressionErrorCodes.UNKNOWN,
                                CompressionException.ErrorScope.ATTACHMENT,
                                "无法更新附件元数据",
                                error));
    }

    private Mono<Void> annotateSkipped(
            String attachmentName, String providerId, long originalSize, long outputSize, Instant attemptedAt) {
        return updateHelper
                .updateWithRetry(Attachment.class, attachmentName, latest -> {
                    AttachmentMetadata.markSkipped(latest, providerId, originalSize, outputSize, attemptedAt);
                    return Mono.just(latest);
                })
                .then();
    }

    private Mono<Void> annotateFailed(String attachmentName, String providerId, CompressionException error) {
        return updateHelper
                .updateWithRetry(Attachment.class, attachmentName, latest -> {
                    AttachmentMetadata.markFailed(latest, providerId, error.getCode(), error.getMessage());
                    return Mono.just(latest);
                })
                .then();
    }

    private Mono<ProcessOutcome> handleFailure(
            String recordName,
            String attachmentName,
            String providerId,
            Throwable throwable,
            boolean willRetryOnRateLimit) {
        var error = normalizeError(throwable);
        if (willRetryOnRateLimit && CompressionErrorCodes.isRetryableRateLimit(error.getCode())) {
            log.warn("Rate limited while compressing attachment {}; scheduling backoff retry", attachmentName);
            return recordStore
                    .requeueForRecovery(recordName)
                    .onErrorResume(ignored -> Mono.empty())
                    .thenReturn(ProcessOutcome.rateLimited(error.getCode(), error.getMessage()));
        }
        log.warn(
                "Compression failed for attachment {} (record={}, provider={}, code={}): {}",
                attachmentName,
                recordName,
                providerId,
                error.getCode(),
                error.getMessage(),
                error);
        var annotate = error.getScope() == CompressionException.ErrorScope.ATTACHMENT
                ? annotateFailed(attachmentName, providerId, error).onErrorResume(ignored -> Mono.empty())
                : Mono.empty();
        var outcome = CompressionErrorCodes.isCircuitBreakerError(error.getCode())
                ? ProcessOutcome.circuitBroken(error.getCode(), error.getMessage())
                : ProcessOutcome.failed(error.getCode(), error.getMessage());
        return annotate.then(recordStore
                        .markFailed(recordName, error.getCode(), error.getMessage())
                        .onErrorResume(ignored -> {
                            log.warn("Failed to update failed record for attachment {}", attachmentName);
                            return Mono.empty();
                        }))
                .thenReturn(outcome);
    }

    private static CompressionException normalizeError(Throwable throwable) {
        if (throwable instanceof CompressionException error) {
            return error;
        }
        return new CompressionException(
                CompressionErrorCodes.UNKNOWN, CompressionException.ErrorScope.ATTACHMENT, "图片压缩失败", throwable);
    }

    private Mono<Long> readFileSize(Path path) {
        return Mono.fromCallable(() -> {
                    try {
                        return Files.size(path);
                    } catch (IOException error) {
                        throw new CompressionException(
                                CompressionErrorCodes.FILE_IO,
                                CompressionException.ErrorScope.ATTACHMENT,
                                "无法读取附件原文件",
                                error);
                    }
                })
                .subscribeOn(Schedulers.boundedElastic());
    }

    private static void validateOriginalSize(CompressionProvider provider, long originalSize) {
        if (originalSize <= 0) {
            throw new CompressionException(
                    CompressionErrorCodes.INVALID_IMAGE, CompressionException.ErrorScope.ATTACHMENT, "图片文件为空");
        }
        long maxBytes = provider.maxInputSizeBytes();
        if (maxBytes > 0 && originalSize > maxBytes) {
            long maxMb = Math.max(1L, maxBytes / (1024L * 1024L));
            throw new CompressionException(
                    CompressionErrorCodes.FILE_TOO_LARGE,
                    CompressionException.ErrorScope.ATTACHMENT,
                    "图片超过 " + provider.displayName() + " " + maxMb + "MB 单文件限制");
        }
    }

    public record ProcessOutcome(
            Status status,
            @Nullable String errorCode,
            @Nullable String errorMessage) {

        public static ProcessOutcome completed() {
            return new ProcessOutcome(Status.COMPLETED, null, null);
        }

        public static ProcessOutcome failed(String errorCode, String errorMessage) {
            return new ProcessOutcome(Status.FAILED, errorCode, errorMessage);
        }

        public static ProcessOutcome rateLimited(String errorCode, String errorMessage) {
            return new ProcessOutcome(Status.RATE_LIMITED, errorCode, errorMessage);
        }

        public static ProcessOutcome circuitBroken(String errorCode, String errorMessage) {
            return new ProcessOutcome(Status.CIRCUIT_BROKEN, errorCode, errorMessage);
        }

        public enum Status {
            COMPLETED,
            FAILED,
            RATE_LIMITED,
            CIRCUIT_BROKEN
        }
    }
}
