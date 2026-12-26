package cc.ryanc.tinyimage.core;

import static run.halo.app.extension.index.query.Queries.contains;
import static run.halo.app.extension.index.query.Queries.equal;
import static run.halo.app.extension.index.query.Queries.in;
import static run.halo.app.extension.index.query.Queries.isNull;

import cc.ryanc.tinyimage.extension.CompressionRecord;
import cc.ryanc.tinyimage.extension.CompressionStatus;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.core.extension.attachment.Attachment;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.ListResult;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.PageRequestImpl;
import run.halo.app.extension.ReactiveExtensionClient;

@Slf4j
@Component
@RequiredArgsConstructor
public class CompressionRecordStore {

    private final ReactiveExtensionClient client;

    private final ExtensionUpdateHelper updateHelper;

    private final AtomicLong mutationVersion = new AtomicLong(0);

    private final List<RecordChangeListener> changeListeners = new CopyOnWriteArrayList<>();

    public long mutationVersion() {
        return mutationVersion.get();
    }

    public void addRecordChangeListener(RecordChangeListener listener) {
        if (listener != null) {
            changeListeners.add(listener);
        }
    }

    private void recordSaved(CompressionRecord record) {
        mutationVersion.incrementAndGet();
        for (var listener : changeListeners) {
            listener.onRecordSaved(record);
        }
    }

    private void recordDeleted(String recordName) {
        mutationVersion.incrementAndGet();
        for (var listener : changeListeners) {
            listener.onRecordDeleted(recordName);
        }
    }

    public interface RecordChangeListener {
        void onRecordSaved(CompressionRecord record);

        void onRecordDeleted(String recordName);
    }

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
        var permalink =
                attachment.getStatus() == null ? null : attachment.getStatus().getPermalink();
        var mediaType =
                attachment.getSpec() == null ? null : attachment.getSpec().getMediaType();
        var now = Instant.now();
        return updateHelper
                .updateWithRetry(CompressionRecord.class, name, existing -> {
                    var spec = ensureSpec(existing);
                    spec.setAttachmentName(attachmentName);
                    spec.setDisplayName(displayName);
                    if (StringUtils.hasText(permalink)) {
                        spec.setPermalink(permalink);
                    }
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
                    spec.setRestoredAt(null);
                    return Mono.just(existing);
                })
                .switchIfEmpty(Mono.defer(() -> {
                    var metadata = new Metadata();
                    metadata.setName(name);
                    var spec = new CompressionRecord.CompressionRecordSpec();
                    spec.setAttachmentName(attachmentName);
                    spec.setDisplayName(displayName);
                    spec.setPermalink(permalink);
                    spec.setMediaType(mediaType);
                    spec.setProvider(providerId);
                    spec.setStatus(CompressionStatus.QUEUED);
                    spec.setOriginalSize(knownOriginalSize != null && knownOriginalSize > 0 ? knownOriginalSize : null);
                    spec.setQueuedAt(now);
                    var record = new CompressionRecord();
                    record.setMetadata(metadata);
                    record.setSpec(spec);
                    return client.create(record);
                }))
                .doOnSuccess(saved -> {
                    if (saved != null) {
                        recordSaved(saved);
                    }
                });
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
            boolean resized,
            @Nullable Integer usageCount,
            @Nullable String usageMonth,
            @Nullable Instant startedAt,
            Instant finishedAt) {
        return markCompressed(
                recordName,
                providerId,
                originalSize,
                compressedSize,
                originalWidth,
                originalHeight,
                compressedWidth,
                compressedHeight,
                resized,
                usageCount,
                usageMonth,
                startedAt,
                finishedAt,
                null);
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
            boolean resized,
            @Nullable Integer usageCount,
            @Nullable String usageMonth,
            @Nullable Instant startedAt,
            Instant finishedAt,
            OriginalBackupStore.@Nullable StoredBackup backup) {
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
            spec.setResized(resized ? Boolean.TRUE : null);
            applyUsage(spec, usageCount, usageMonth);
            applyBackup(spec, backup);
            spec.setRestoredAt(null);
            spec.setErrorCode(null);
            spec.setErrorMessage(null);
            finish(spec, startedAt, finishedAt);
        });
    }

    public Mono<CompressionRecord> markCompressedFromAttachment(
            String recordName, String providerId, Attachment attachment) {
        return markCompressedFromAttachment(recordName, providerId, attachment, null);
    }

    public Mono<CompressionRecord> markCompressedFromAttachment(
            String recordName,
            String providerId,
            Attachment attachment,
            OriginalBackupStore.@Nullable StoredBackup backup) {
        var originalSize = parseLong(AttachmentMetadata.annotation(attachment, AttachmentMetadata.ORIGINAL_SIZE));
        var savedBytes = parseLong(AttachmentMetadata.annotation(attachment, AttachmentMetadata.SAVED_BYTES));
        var resized = "true".equalsIgnoreCase(AttachmentMetadata.label(attachment, AttachmentMetadata.RESIZED));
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
                resized,
                null,
                null,
                compressedAt,
                compressedAt != null ? compressedAt : Instant.now(),
                backup);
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
            spec.setResized(null);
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

    public Mono<CompressionRecord> markRestored(String recordName, Instant restoredAt) {
        return markRestored(recordName, restoredAt, true);
    }

    public Mono<CompressionRecord> markRestoredKeepingBackup(String recordName, Instant restoredAt) {
        return markRestored(recordName, restoredAt, false);
    }

    private Mono<CompressionRecord> markRestored(String recordName, Instant restoredAt, boolean clearBackup) {
        return updateRecord(recordName, spec -> {
            spec.setStatus(CompressionStatus.RESTORED);
            spec.setCompressedSize(null);
            spec.setSavedBytes(0L);
            spec.setCompressedWidth(null);
            spec.setCompressedHeight(null);
            spec.setResized(null);
            if (clearBackup) {
                clearBackupFields(spec);
            }
            spec.setRestoredAt(restoredAt);
            spec.setErrorCode(null);
            spec.setErrorMessage(null);
        });
    }

    public Mono<CompressionRecord> clearBackup(String recordName) {
        return updateRecord(recordName, CompressionRecordStore::clearBackupFields);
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

    public Mono<Void> deleteIfQueued(String recordName) {
        return client.fetch(CompressionRecord.class, recordName)
                .filter(record -> record.getSpec() != null && record.getSpec().getStatus() == CompressionStatus.QUEUED)
                .flatMap(client::delete)
                .doOnSuccess(deleted -> {
                    if (deleted != null) {
                        recordDeleted(recordName);
                    }
                })
                .onErrorResume(error -> {
                    log.debug("Failed to delete cancelled queued record {}: {}", recordName, error.getMessage());
                    return Mono.empty();
                })
                .then();
    }

    public Mono<Void> deleteByName(String recordName) {
        if (!StringUtils.hasText(recordName)) {
            return Mono.empty();
        }
        return client.fetch(CompressionRecord.class, recordName)
                .flatMap(client::delete)
                .doOnSuccess(deleted -> {
                    if (deleted != null) {
                        recordDeleted(recordName);
                    }
                })
                .then();
    }

    public Flux<CompressionRecord> listByAttachmentName(String attachmentName) {
        if (!StringUtils.hasText(attachmentName)) {
            return Flux.empty();
        }
        var options = ListOptions.builder()
                .fieldQuery(equal(CompressionRecord.INDEX_ATTACHMENT_NAME, attachmentName))
                .andQuery(isNull("metadata.deletionTimestamp"))
                .build();
        return client.listAll(CompressionRecord.class, options, Sort.unsorted());
    }

    public Mono<Void> deleteByAttachmentName(String attachmentName) {
        return listByAttachmentName(attachmentName)
                .flatMap(record -> client.delete(record)
                        .doOnSuccess(ignored -> {
                            if (record.getMetadata() != null
                                    && StringUtils.hasText(record.getMetadata().getName())) {
                                recordDeleted(record.getMetadata().getName());
                            }
                        })
                        .onErrorResume(error -> {
                            log.debug(
                                    "Failed to clean up CompressionRecord {} for deleted attachment {}",
                                    record.getMetadata().getName(),
                                    attachmentName);
                            return Mono.empty();
                        }))
                .then();
    }

    public Flux<CompressionRecord> listBackups() {
        var options = ListOptions.builder()
                .fieldQuery(equal(CompressionRecord.INDEX_BACKUP_AVAILABLE, "true"))
                .andQuery(isNull("metadata.deletionTimestamp"))
                .build();
        return client.listAll(CompressionRecord.class, options, Sort.unsorted());
    }

    public Mono<ListResult<CompressionRecord>> listBackupPage(@Nullable String keyword, int page, int size) {
        var builder = ListOptions.builder()
                .fieldQuery(equal(CompressionRecord.INDEX_BACKUP_AVAILABLE, "true"))
                .andQuery(isNull("metadata.deletionTimestamp"));
        if (StringUtils.hasText(keyword)) {
            builder.andQuery(contains(
                    CompressionRecord.INDEX_DISPLAY_NAME, keyword.trim().toLowerCase(Locale.ROOT)));
        }
        var sort = Sort.by(Sort.Order.desc(CompressionRecord.INDEX_SORT_TIME), Sort.Order.asc("metadata.name"));
        return client.listBy(CompressionRecord.class, builder.build(), PageRequestImpl.of(page, size, sort));
    }

    public Mono<CompressionRecord> find(String recordName) {
        return client.fetch(CompressionRecord.class, recordName);
    }

    public Flux<CompressionRecord> listAll() {
        var options = ListOptions.builder()
                .fieldQuery(isNull("metadata.deletionTimestamp"))
                .build();
        return client.listAll(CompressionRecord.class, options, Sort.unsorted());
    }

    public Flux<CompressionRecord> listByStatuses(Set<CompressionStatus> statuses) {
        if (statuses == null || statuses.isEmpty()) {
            return Flux.empty();
        }
        List<Object> values = statuses.stream()
                .map(status -> (Object) status.name().toLowerCase(Locale.ROOT))
                .toList();
        var options = ListOptions.builder()
                .fieldQuery(in(CompressionRecord.INDEX_STATUS, values))
                .andQuery(isNull("metadata.deletionTimestamp"))
                .build();
        return client.listAll(CompressionRecord.class, options, Sort.unsorted());
    }

    public Mono<ListResult<CompressionRecord>> listPage(
            @Nullable String status, @Nullable String provider, @Nullable String keyword, int page, int size) {
        var builder = ListOptions.builder().fieldQuery(isNull("metadata.deletionTimestamp"));
        if (StringUtils.hasText(status)) {
            var normalizedStatus = status.trim().toLowerCase(Locale.ROOT);
            if ("processing".equals(normalizedStatus)) {
                builder.andQuery(in(CompressionRecord.INDEX_STATUS, "queued", "running"));
            } else {
                builder.andQuery(equal(CompressionRecord.INDEX_STATUS, normalizedStatus));
            }
        }
        if (StringUtils.hasText(provider)) {
            builder.andQuery(equal(CompressionRecord.INDEX_PROVIDER, provider.trim()));
        }
        if (StringUtils.hasText(keyword)) {
            builder.andQuery(contains(
                    CompressionRecord.INDEX_DISPLAY_NAME, keyword.trim().toLowerCase(Locale.ROOT)));
        }
        var sort = Sort.by(Sort.Order.desc(CompressionRecord.INDEX_SORT_TIME), Sort.Order.asc("metadata.name"));
        return client.listBy(CompressionRecord.class, builder.build(), PageRequestImpl.of(page, size, sort));
    }

    private Mono<CompressionRecord> updateRecord(
            String recordName, Consumer<CompressionRecord.CompressionRecordSpec> mutator) {
        return updateHelper
                .updateWithRetry(CompressionRecord.class, recordName, record -> {
                    mutator.accept(ensureSpec(record));
                    return Mono.just(record);
                })
                .doOnSuccess(saved -> {
                    if (saved != null) {
                        recordSaved(saved);
                    }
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
        spec.setResized(null);
    }

    private static void applyUsage(
            CompressionRecord.CompressionRecordSpec spec, @Nullable Integer usageCount, @Nullable String usageMonth) {
        if (usageCount != null) {
            spec.setUsageCount(usageCount);
            spec.setUsageMonth(usageMonth);
        }
    }

    private static void applyBackup(
            CompressionRecord.CompressionRecordSpec spec, OriginalBackupStore.@Nullable StoredBackup backup) {
        if (backup != null) {
            spec.setBackupFileName(backup.fileName());
            spec.setBackupSize(backup.size());
            spec.setBackupCreatedAt(backup.createdAt());
        } else {
            clearBackupFields(spec);
        }
    }

    private static void clearBackupFields(CompressionRecord.CompressionRecordSpec spec) {
        spec.setBackupFileName(null);
        spec.setBackupSize(null);
        spec.setBackupCreatedAt(null);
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
