package cc.ryanc.tinyimage.core;

import cc.ryanc.tinyimage.extension.CompressionRecord;
import cc.ryanc.tinyimage.extension.CompressionStatus;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.attachment.Attachment;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;

@Component
@RequiredArgsConstructor
public class CompressionRecordStore {

    private final ReactiveExtensionClient client;

    public static String recordName(String attachmentName, String providerId) {
        return UUID.nameUUIDFromBytes((attachmentName + ":" + providerId).getBytes(StandardCharsets.UTF_8))
                .toString();
    }

    public Mono<CompressionRecord> markQueued(
            Attachment attachment, String providerId, @Nullable Long knownOriginalSize) {
        var attachmentName = attachment.getMetadata().getName();
        var name = recordName(attachmentName, providerId);
        var displayName =
                attachment.getSpec() == null ? null : attachment.getSpec().getDisplayName();
        var mediaType =
                attachment.getSpec() == null ? null : attachment.getSpec().getMediaType();
        var now = Instant.now();
        return client.fetch(CompressionRecord.class, name)
                .flatMap(existing -> {
                    var spec = ensureSpec(existing);
                    spec.setAttachmentName(attachmentName);
                    spec.setDisplayName(displayName);
                    spec.setMediaType(mediaType);
                    spec.setProvider(providerId);
                    spec.setStatus(CompressionStatus.QUEUED);
                    if (knownOriginalSize != null && knownOriginalSize > 0) {
                        spec.setOriginalSize(knownOriginalSize);
                    }
                    clearResult(spec);
                    spec.setErrorCode(null);
                    spec.setErrorMessage(null);
                    spec.setQueuedAt(now);
                    spec.setStartedAt(null);
                    spec.setFinishedAt(null);
                    spec.setDurationMs(null);
                    return client.update(existing);
                })
                .switchIfEmpty(Mono.defer(() -> {
                    var metadata = new Metadata();
                    metadata.setName(name);
                    var spec = new CompressionRecord.CompressionRecordSpec();
                    spec.setAttachmentName(attachmentName);
                    spec.setDisplayName(displayName);
                    spec.setMediaType(mediaType);
                    spec.setProvider(providerId);
                    spec.setStatus(CompressionStatus.QUEUED);
                    spec.setOriginalSize(knownOriginalSize != null && knownOriginalSize > 0 ? knownOriginalSize : null);
                    spec.setQueuedAt(now);
                    var record = new CompressionRecord();
                    record.setMetadata(metadata);
                    record.setSpec(spec);
                    return client.create(record);
                }));
    }

    public Mono<CompressionRecord> markRunning(String recordName, Instant startedAt) {
        return updateRecord(recordName, spec -> {
            spec.setStatus(CompressionStatus.RUNNING);
            spec.setStartedAt(startedAt);
            spec.setFinishedAt(null);
            spec.setDurationMs(null);
            spec.setErrorCode(null);
            spec.setErrorMessage(null);
            clearResult(spec);
        });
    }

    public Mono<CompressionRecord> markCompressed(
            String recordName,
            String providerId,
            long originalSize,
            long compressedSize,
            @Nullable Integer originalWidth,
            @Nullable Integer originalHeight,
            @Nullable Integer compressedWidth,
            @Nullable Integer compressedHeight,
            @Nullable Integer usageCount,
            @Nullable String usageMonth,
            @Nullable Instant startedAt,
            Instant finishedAt) {
        return updateRecord(recordName, spec -> {
            spec.setProvider(providerId);
            spec.setStatus(CompressionStatus.COMPRESSED);
            spec.setOriginalSize(originalSize);
            spec.setCompressedSize(compressedSize);
            spec.setSavedBytes(Math.max(0, originalSize - compressedSize));
            spec.setOriginalWidth(originalWidth);
            spec.setOriginalHeight(originalHeight);
            spec.setCompressedWidth(compressedWidth);
            spec.setCompressedHeight(compressedHeight);
            applyUsage(spec, usageCount, usageMonth);
            spec.setErrorCode(null);
            spec.setErrorMessage(null);
            finish(spec, startedAt, finishedAt);
        });
    }

    public Mono<CompressionRecord> markCompressedFromAttachment(
            String recordName, String providerId, Attachment attachment) {
        var originalSize = parseLong(AttachmentMetadata.annotation(attachment, AttachmentMetadata.ORIGINAL_SIZE));
        var savedBytes = parseLong(AttachmentMetadata.annotation(attachment, AttachmentMetadata.SAVED_BYTES));
        var compressedSize =
                attachment.getSpec() == null || attachment.getSpec().getSize() == null
                        ? null
                        : attachment.getSpec().getSize();
        long resolvedCompressed = compressedSize != null ? compressedSize : 0;
        long resolvedOriginal =
                originalSize != null ? originalSize : resolvedCompressed + (savedBytes != null ? savedBytes : 0);
        var compressedAt = parseInstant(AttachmentMetadata.annotation(attachment, AttachmentMetadata.COMPRESSED_AT));
        return markCompressed(
                recordName,
                providerId,
                resolvedOriginal,
                resolvedCompressed,
                null,
                null,
                null,
                null,
                null,
                null,
                compressedAt,
                compressedAt != null ? compressedAt : Instant.now());
    }

    public Mono<CompressionRecord> markSkipped(
            String recordName,
            String providerId,
            long originalSize,
            long outputSize,
            @Nullable Integer originalWidth,
            @Nullable Integer originalHeight,
            @Nullable Integer compressedWidth,
            @Nullable Integer compressedHeight,
            @Nullable Integer usageCount,
            @Nullable String usageMonth,
            @Nullable Instant startedAt,
            Instant finishedAt) {
        return updateRecord(recordName, spec -> {
            spec.setProvider(providerId);
            spec.setStatus(CompressionStatus.SKIPPED);
            spec.setOriginalSize(originalSize);
            spec.setCompressedSize(outputSize);
            spec.setSavedBytes(0L);
            spec.setOriginalWidth(originalWidth);
            spec.setOriginalHeight(originalHeight);
            spec.setCompressedWidth(compressedWidth);
            spec.setCompressedHeight(compressedHeight);
            applyUsage(spec, usageCount, usageMonth);
            spec.setErrorCode(null);
            spec.setErrorMessage(null);
            finish(spec, startedAt, finishedAt);
        });
    }

    public Mono<CompressionRecord> markFailed(String recordName, String errorCode, String errorMessage) {
        var finishedAt = Instant.now();
        return updateRecord(recordName, spec -> {
            spec.setStatus(CompressionStatus.FAILED);
            spec.setErrorCode(errorCode);
            spec.setErrorMessage(AttachmentMetadata.sanitizeMessage(errorMessage));
            clearResult(spec);
            finish(spec, spec.getStartedAt(), finishedAt);
        });
    }

    public Mono<CompressionRecord> requeueForRecovery(String recordName) {
        return updateRecord(recordName, spec -> {
            spec.setStatus(CompressionStatus.QUEUED);
            spec.setQueuedAt(Instant.now());
            spec.setStartedAt(null);
            spec.setFinishedAt(null);
            spec.setDurationMs(null);
            spec.setErrorCode(null);
            spec.setErrorMessage(null);
        });
    }

    public Mono<CompressionRecord> find(String recordName) {
        return client.fetch(CompressionRecord.class, recordName);
    }

    public Flux<CompressionRecord> listAll() {
        return client.listAll(CompressionRecord.class, new ListOptions(), Sort.unsorted());
    }

    private Mono<CompressionRecord> updateRecord(
            String recordName, Consumer<CompressionRecord.CompressionRecordSpec> mutator) {
        return client.fetch(CompressionRecord.class, recordName).flatMap(record -> {
            mutator.accept(ensureSpec(record));
            return client.update(record);
        });
    }

    private static CompressionRecord.CompressionRecordSpec ensureSpec(CompressionRecord record) {
        if (record.getSpec() == null) {
            record.setSpec(new CompressionRecord.CompressionRecordSpec());
        }
        return record.getSpec();
    }

    private static void clearResult(CompressionRecord.CompressionRecordSpec spec) {
        spec.setCompressedSize(null);
        spec.setSavedBytes(null);
        spec.setOriginalWidth(null);
        spec.setOriginalHeight(null);
        spec.setCompressedWidth(null);
        spec.setCompressedHeight(null);
    }

    private static void applyUsage(
            CompressionRecord.CompressionRecordSpec spec, @Nullable Integer usageCount, @Nullable String usageMonth) {
        if (usageCount != null) {
            spec.setUsageCount(usageCount);
            spec.setUsageMonth(usageMonth);
        }
    }

    private static void finish(
            CompressionRecord.CompressionRecordSpec spec, @Nullable Instant startedAt, Instant finishedAt) {
        var effectiveStartedAt = startedAt != null ? startedAt : spec.getStartedAt();
        if (effectiveStartedAt != null) {
            spec.setStartedAt(effectiveStartedAt);
            spec.setDurationMs(
                    Math.max(0, Duration.between(effectiveStartedAt, finishedAt).toMillis()));
        }
        spec.setFinishedAt(finishedAt);
    }

    private static Long parseLong(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException error) {
            return null;
        }
    }

    private static Instant parseInstant(@Nullable String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        try {
            return Instant.parse(value.trim());
        } catch (RuntimeException error) {
            return null;
        }
    }
}
