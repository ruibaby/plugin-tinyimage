package cc.ryanc.tinyimage.core;

import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.util.StringUtils;
import run.halo.app.core.extension.attachment.Attachment;

/**
 * Manages TinyImage metadata on Halo {@link Attachment} resources.
 *
 * <p>Low-cardinality, queryable state fields ({@link #STATUS}, {@link #PROVIDER}, {@link #RESIZED}) are stored in
 * {@code metadata.labels} so Halo's native label index supports fast {@code countBy} and filtered queries.
 * High-cardinality details ({@link #ORIGINAL_SIZE}, {@link #SAVED_BYTES}, {@link #COMPRESSED_AT}, {@link #ERROR_CODE},
 * {@link #ERROR_MESSAGE}) are stored in {@code metadata.annotations}.
 */
public final class AttachmentMetadata {

    public static final String PREFIX = "tinyimage.halo.run/";

    // Indexed labels (metadata.labels)
    public static final String STATUS = PREFIX + "status";

    public static final String PROVIDER = PREFIX + "provider";

    public static final String RESIZED = PREFIX + "resized";

    // Detail annotations (metadata.annotations)
    public static final String ORIGINAL_SIZE = PREFIX + "original-size";

    public static final String SAVED_BYTES = PREFIX + "saved-bytes";

    public static final String COMPRESSED_AT = PREFIX + "compressed-at";

    public static final String ERROR_CODE = PREFIX + "error-code";

    public static final String ERROR_MESSAGE = PREFIX + "error-message";

    public static final String STATUS_COMPRESSED = "compressed";

    public static final String STATUS_SKIPPED = "skipped";

    public static final String STATUS_FAILED = "failed";

    public static final String STATUS_RESTORED = "restored";

    private static final int MAX_ERROR_MESSAGE_LENGTH = 240;

    private AttachmentMetadata() {}

    @Nullable
    public static String status(Attachment attachment) {
        return label(attachment, STATUS);
    }

    public static boolean isCompressed(Attachment attachment) {
        return STATUS_COMPRESSED.equals(normalizeStatus(status(attachment)));
    }

    public static boolean isSkipped(Attachment attachment) {
        return STATUS_SKIPPED.equals(normalizeStatus(status(attachment)));
    }

    public static boolean isFailed(Attachment attachment) {
        return STATUS_FAILED.equals(normalizeStatus(status(attachment)));
    }

    public static boolean isRestored(Attachment attachment) {
        return STATUS_RESTORED.equals(normalizeStatus(status(attachment)));
    }

    public static boolean isProcessed(Attachment attachment) {
        return isCompressed(attachment) || isSkipped(attachment);
    }

    public static boolean isExcludedFromBulkScan(Attachment attachment) {
        return isProcessed(attachment) || isRestored(attachment);
    }

    @Nullable
    public static String label(Attachment attachment, String key) {
        if (attachment == null
                || attachment.getMetadata() == null
                || attachment.getMetadata().getLabels() == null) {
            return null;
        }
        return attachment.getMetadata().getLabels().get(key);
    }

    @Nullable
    public static String annotation(Attachment attachment, String key) {
        if (attachment == null
                || attachment.getMetadata() == null
                || attachment.getMetadata().getAnnotations() == null) {
            return null;
        }
        return attachment.getMetadata().getAnnotations().get(key);
    }

    public static void markCompressed(
            Attachment attachment, String provider, long originalSize, long compressedSize, Instant compressedAt) {
        markCompressed(attachment, provider, originalSize, compressedSize, compressedAt, false);
    }

    public static void markCompressed(
            Attachment attachment,
            String provider,
            long originalSize,
            long compressedSize,
            Instant compressedAt,
            boolean resized) {
        var labels = mutableLabels(attachment);
        labels.put(STATUS, STATUS_COMPRESSED);
        labels.put(PROVIDER, provider);
        if (resized) {
            labels.put(RESIZED, "true");
        } else {
            labels.remove(RESIZED);
        }
        attachment.getMetadata().setLabels(labels);

        var annotations = mutableAnnotations(attachment);
        annotations.put(ORIGINAL_SIZE, Long.toString(originalSize));
        annotations.put(SAVED_BYTES, Long.toString(Math.max(0, originalSize - compressedSize)));
        annotations.put(COMPRESSED_AT, compressedAt.toString());
        annotations.remove(ERROR_CODE);
        annotations.remove(ERROR_MESSAGE);
        attachment.getMetadata().setAnnotations(annotations);
    }

    public static void markSkipped(
            Attachment attachment, String provider, long originalSize, long outputSize, Instant attemptedAt) {
        var labels = mutableLabels(attachment);
        labels.put(STATUS, STATUS_SKIPPED);
        labels.put(PROVIDER, provider);
        labels.remove(RESIZED);
        attachment.getMetadata().setLabels(labels);

        var annotations = mutableAnnotations(attachment);
        annotations.put(ORIGINAL_SIZE, Long.toString(originalSize));
        annotations.put(SAVED_BYTES, "0");
        annotations.put(COMPRESSED_AT, attemptedAt.toString());
        annotations.remove(ERROR_CODE);
        annotations.remove(ERROR_MESSAGE);
        attachment.getMetadata().setAnnotations(annotations);
    }

    public static void markFailed(Attachment attachment, String provider, String errorCode, String errorMessage) {
        var labels = mutableLabels(attachment);
        labels.put(STATUS, STATUS_FAILED);
        labels.put(PROVIDER, provider);
        labels.remove(RESIZED);
        attachment.getMetadata().setLabels(labels);

        var annotations = mutableAnnotations(attachment);
        annotations.put(ERROR_CODE, errorCode);
        annotations.put(ERROR_MESSAGE, sanitizeMessage(errorMessage));
        annotations.remove(ORIGINAL_SIZE);
        annotations.remove(SAVED_BYTES);
        annotations.remove(COMPRESSED_AT);
        attachment.getMetadata().setAnnotations(annotations);
    }

    public static void markRestored(Attachment attachment) {
        var labels = mutableLabels(attachment);
        labels.put(STATUS, STATUS_RESTORED);
        labels.remove(PROVIDER);
        labels.remove(RESIZED);
        attachment.getMetadata().setLabels(labels);

        clearTinyImageAnnotations(attachment);
    }

    public static void clear(Attachment attachment) {
        if (attachment == null || attachment.getMetadata() == null) {
            return;
        }
        if (attachment.getMetadata().getLabels() != null) {
            var labels = mutableLabels(attachment);
            labels.remove(STATUS);
            labels.remove(PROVIDER);
            labels.remove(RESIZED);
            attachment.getMetadata().setLabels(labels);
        }
        clearTinyImageAnnotations(attachment);
    }

    private static void clearTinyImageAnnotations(Attachment attachment) {
        if (attachment == null
                || attachment.getMetadata() == null
                || attachment.getMetadata().getAnnotations() == null) {
            return;
        }
        var annotations = mutableAnnotations(attachment);
        annotations.remove(ORIGINAL_SIZE);
        annotations.remove(SAVED_BYTES);
        annotations.remove(COMPRESSED_AT);
        annotations.remove(ERROR_CODE);
        annotations.remove(ERROR_MESSAGE);
        attachment.getMetadata().setAnnotations(annotations);
    }

    public static String sanitizeMessage(@Nullable String message) {
        if (!StringUtils.hasText(message)) {
            return "";
        }
        var sanitized = message.replaceAll("[\\p{Cntrl}\\s]+", " ").trim();
        if (sanitized.length() <= MAX_ERROR_MESSAGE_LENGTH) {
            return sanitized;
        }
        return sanitized.substring(0, MAX_ERROR_MESSAGE_LENGTH);
    }

    public static String normalizeStatus(@Nullable String status) {
        return status == null ? "" : status.trim().toLowerCase(Locale.ROOT);
    }

    private static Map<String, String> mutableLabels(Attachment attachment) {
        Map<String, String> labels = attachment.getMetadata().getLabels();
        return labels == null ? new HashMap<>() : new HashMap<>(labels);
    }

    private static Map<String, String> mutableAnnotations(Attachment attachment) {
        Map<String, String> annotations = attachment.getMetadata().getAnnotations();
        return annotations == null ? new HashMap<>() : new HashMap<>(annotations);
    }
}
