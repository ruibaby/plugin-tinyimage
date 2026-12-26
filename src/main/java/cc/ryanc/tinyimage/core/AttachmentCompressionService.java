package cc.ryanc.tinyimage.core;

import cc.ryanc.tinyimage.provider.CompressionErrorCodes;
import cc.ryanc.tinyimage.provider.CompressionException;
import cc.ryanc.tinyimage.provider.CompressionProviderRegistry;
import cc.ryanc.tinyimage.provider.CompressionRequest;
import cc.ryanc.tinyimage.provider.CompressionResult;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import run.halo.app.core.extension.attachment.Attachment;
import run.halo.app.extension.ReactiveExtensionClient;

@Slf4j
@Service
@RequiredArgsConstructor
public class AttachmentCompressionService {

    private static final long TINYPNG_MAX_INPUT_BYTES = 500L * 1024 * 1024;

    private final ReactiveExtensionClient client;

    private final CompressionProviderRegistry providerRegistry;

    private final CompressionRecordStore recordStore;

    private final LocalAttachmentStore localStore;

    public Mono<Void> process(String recordName, String attachmentName, String providerId) {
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
                        .flatMap(attachment -> processAttachment(recordName, attachment, providerId, startedAt)))
                .onErrorResume(error -> handleFailure(recordName, attachmentName, providerId, error))
                .then();
    }

    private Mono<Void> processAttachment(
            String recordName, Attachment attachment, String providerId, Instant startedAt) {
        var attachmentName = attachment.getMetadata().getName();
        var status = AttachmentMetadata.normalizeStatus(AttachmentMetadata.status(attachment));
        if (AttachmentMetadata.STATUS_COMPRESSED.equals(status)) {
            return recordStore
                    .markCompressedFromAttachment(recordName, providerId, attachment)
                    .then();
        }
        if (AttachmentMetadata.STATUS_SKIPPED.equals(status)) {
            var size = attachment.getSpec() == null || attachment.getSpec().getSize() == null
                    ? 0L
                    : attachment.getSpec().getSize();
            var now = Instant.now();
            return recordStore
                    .markSkipped(recordName, providerId, size, size, null, null, null, null, null, null, startedAt, now)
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
                    "仅支持 PNG、JPEG 和 WebP 图片");
        }
        if (!localStore.isLocal(attachment)) {
            throw new CompressionException(
                    CompressionErrorCodes.STORAGE_UNSUPPORTED,
                    CompressionException.ErrorScope.ATTACHMENT,
                    "当前存储策略不支持直接压缩");
        }
        var normalizedMediaType = cc.ryanc.tinyimage.provider.CompressionProvider.normalizeMediaType(mediaType);
        var fileName = attachment.getSpec() == null
                ? attachmentName
                : attachment.getSpec().getDisplayName();
        return localStore
                .resolve(attachment)
                .flatMap(sourceFile -> readFileSize(sourceFile).flatMap(originalSize -> {
                    validateOriginalSize(originalSize);
                    var request = new CompressionRequest(
                            attachmentName,
                            fileName == null ? attachmentName : fileName,
                            normalizedMediaType,
                            sourceFile,
                            originalSize);
                    return provider.compress(request)
                            .flatMap(result -> handleResult(
                                    recordName,
                                    attachmentName,
                                    providerId,
                                    sourceFile,
                                    originalSize,
                                    result,
                                    startedAt));
                }));
    }

    private Mono<Void> handleResult(
            String recordName,
            String attachmentName,
            String providerId,
            Path sourceFile,
            long originalSize,
            CompressionResult result,
            Instant startedAt) {
        var compressedFile = result.compressedFile();
        return Mono.defer(() -> {
                    if (!result.improved()) {
                        return handleSkipped(
                                recordName, attachmentName, providerId, sourceFile, originalSize, result, startedAt);
                    }
                    return handleCompressed(
                            recordName, attachmentName, providerId, sourceFile, originalSize, result, startedAt);
                })
                .doFinally(signal -> localStore.deleteQuietly(compressedFile));
    }

    private Mono<Void> handleSkipped(
            String recordName,
            String attachmentName,
            String providerId,
            Path sourceFile,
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
                                finishedAt)
                        .onErrorResume(error -> {
                            log.warn("Failed to update skipped record for attachment {}", attachmentName);
                            return Mono.empty();
                        })))
                .then();
    }

    private Mono<Void> handleCompressed(
            String recordName,
            String attachmentName,
            String providerId,
            Path sourceFile,
            long originalSize,
            CompressionResult result,
            Instant startedAt) {
        var finishedAt = Instant.now();
        var compressedSize = result.compressedSize();
        return verifyUnchanged(sourceFile, originalSize)
                .then(Mono.fromCallable(() -> localStore.createBackup(sourceFile))
                        .subscribeOn(Schedulers.boundedElastic()))
                .flatMap(backup -> {
                    var update = Mono.fromRunnable(() -> localStore.install(sourceFile, result.compressedFile()))
                            .subscribeOn(Schedulers.boundedElastic())
                            .then(Mono.fromRunnable(() -> localStore.deleteThumbnails(sourceFile))
                                    .subscribeOn(Schedulers.boundedElastic()))
                            .then(updateAttachmentCompressed(
                                    attachmentName, providerId, sourceFile, originalSize, compressedSize, finishedAt));
                    return update.onErrorResume(error -> Mono.fromRunnable(() -> restoreBackup(sourceFile, backup))
                                    .subscribeOn(Schedulers.boundedElastic())
                                    .then(Mono.error(error)))
                            .doFinally(signal -> localStore.deleteQuietly(backup));
                })
                .then(Mono.defer(() -> recordStore
                        .markCompressed(
                                recordName,
                                providerId,
                                originalSize,
                                compressedSize,
                                result.originalWidth(),
                                result.originalHeight(),
                                result.compressedWidth(),
                                result.compressedHeight(),
                                result.usageCount(),
                                result.usageMonth(),
                                startedAt,
                                finishedAt)
                        .onErrorResume(error -> {
                            log.warn(
                                    "Attachment {} was compressed but its record could not be updated; startup recovery will reconcile it",
                                    attachmentName);
                            return Mono.empty();
                        })))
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
            Instant compressedAt) {
        return client.fetch(Attachment.class, attachmentName)
                .switchIfEmpty(Mono.error(new CompressionException(
                        CompressionErrorCodes.ATTACHMENT_NOT_FOUND,
                        CompressionException.ErrorScope.ATTACHMENT,
                        "附件不存在")))
                .flatMap(latest -> {
                    var latestPath = localStore.resolveBlocking(latest);
                    if (!latestPath.equals(expectedPath)) {
                        return Mono.error(new CompressionException(
                                CompressionErrorCodes.ATTACHMENT_CHANGED,
                                CompressionException.ErrorScope.ATTACHMENT,
                                "压缩期间附件路径已发生变化"));
                    }
                    if (latest.getSpec() == null) {
                        latest.setSpec(new Attachment.AttachmentSpec());
                    }
                    AttachmentMetadata.markCompressed(latest, providerId, originalSize, compressedSize, compressedAt);
                    latest.getSpec().setSize(compressedSize);
                    return client.update(latest);
                })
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
        return client.fetch(Attachment.class, attachmentName)
                .flatMap(latest -> {
                    AttachmentMetadata.markSkipped(latest, providerId, originalSize, outputSize, attemptedAt);
                    return client.update(latest);
                })
                .then();
    }

    private Mono<Void> annotateFailed(String attachmentName, String providerId, CompressionException error) {
        return client.fetch(Attachment.class, attachmentName)
                .flatMap(latest -> {
                    AttachmentMetadata.markFailed(latest, providerId, error.getCode(), error.getMessage());
                    return client.update(latest);
                })
                .then();
    }

    private Mono<Void> handleFailure(String recordName, String attachmentName, String providerId, Throwable throwable) {
        var error = normalizeError(throwable);
        log.warn("Compression failed for attachment {} with code {}", attachmentName, error.getCode());
        if (log.isDebugEnabled()) {
            log.debug("Compression failure details for attachment {}", attachmentName, error);
        }
        var annotate = error.getScope() == CompressionException.ErrorScope.ATTACHMENT
                ? annotateFailed(attachmentName, providerId, error).onErrorResume(ignored -> Mono.empty())
                : Mono.empty();
        return annotate.then(recordStore
                        .markFailed(recordName, error.getCode(), error.getMessage())
                        .onErrorResume(ignored -> {
                            log.warn("Failed to update failed record for attachment {}", attachmentName);
                            return Mono.empty();
                        }))
                .then();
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

    private static void validateOriginalSize(long originalSize) {
        if (originalSize <= 0) {
            throw new CompressionException(
                    CompressionErrorCodes.INVALID_IMAGE, CompressionException.ErrorScope.ATTACHMENT, "图片文件为空");
        }
        if (originalSize > TINYPNG_MAX_INPUT_BYTES) {
            throw new CompressionException(
                    CompressionErrorCodes.INVALID_IMAGE,
                    CompressionException.ErrorScope.ATTACHMENT,
                    "图片超过 TinyPNG 500MB 限制");
        }
    }

    private void restoreBackup(Path target, Path backup) {
        try {
            localStore.restore(target, backup);
        } catch (RuntimeException error) {
            log.error("Failed to roll back attachment file after metadata update failure", error);
        }
    }
}
