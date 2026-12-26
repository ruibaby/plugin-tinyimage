package cc.ryanc.tinyimage.core;

import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.util.StringUtils;
import run.halo.app.core.extension.attachment.Attachment;

public final class AttachmentMetadata {

    public static final String PREFIX = "tinyimage.halo.run/";

    public static final String STATUS = PREFIX + "status";

    public static final String PROVIDER = PREFIX + "provider";

    public static final String ORIGINAL_SIZE = PREFIX + "original-size";

    public static final String SAVED_BYTES = PREFIX + "saved-bytes";

    public static final String COMPRESSED_AT = PREFIX + "compressed-at";

    public static final String RESIZED = PREFIX + "resized";

    public static final String ERROR_CODE = PREFIX + "error-code";

    public static final String ERROR_MESSAGE = PREFIX + "error-message";

    public static final String STATUS_COMPRESSED = "compressed";

    public static final String STATUS_SKIPPED = "skipped";

    public static final String STATUS_FAILED = "failed";

    private static final int MAX_ERROR_MESSAGE_LENGTH = 240;

    private AttachmentMetadata() {}

    @Nullable
    public static String status(Attachment attachment) {
        return annotation(attachment, STATUS);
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

    public static boolean isProcessed(Attachment attachment) {
        return isCompressed(attachment) || isSkipped(attachment);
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
        var annotations = mutableAnnotations(attachment);
        annotations.put(STATUS, STATUS_COMPRESSED);
        annotations.put(PROVIDER, provider);
        annotations.put(ORIGINAL_SIZE, Long.toString(originalSize));
        annotations.put(SAVED_BYTES, Long.toString(Math.max(0, originalSize - compressedSize)));
        annotations.put(COMPRESSED_AT, compressedAt.toString());
        if (resized) {
            annotations.put(RESIZED, "true");
        } else {
            annotations.remove(RESIZED);
        }
        annotations.remove(ERROR_CODE);
        annotations.remove(ERROR_MESSAGE);
        attachment.getMetadata().setAnnotations(annotations);
    }

    public static void markSkipped(
            Attachment attachment, String provider, long originalSize, long outputSize, Instant attemptedAt) {
        var annotations = mutableAnnotations(attachment);
        annotations.put(STATUS, STATUS_SKIPPED);
        annotations.put(PROVIDER, provider);
        annotations.put(ORIGINAL_SIZE, Long.toString(originalSize));
        annotations.put(SAVED_BYTES, "0");
        annotations.put(COMPRESSED_AT, attemptedAt.toString());
        annotations.remove(RESIZED);
        annotations.remove(ERROR_CODE);
        annotations.remove(ERROR_MESSAGE);
        attachment.getMetadata().setAnnotations(annotations);
    }

    public static void markFailed(Attachment attachment, String provider, String errorCode, String errorMessage) {
        var annotations = mutableAnnotations(attachment);
        annotations.put(STATUS, STATUS_FAILED);
        annotations.put(PROVIDER, provider);
        annotations.put(ERROR_CODE, errorCode);
        annotations.put(ERROR_MESSAGE, sanitizeMessage(errorMessage));
        annotations.remove(ORIGINAL_SIZE);
        annotations.remove(SAVED_BYTES);
        annotations.remove(COMPRESSED_AT);
        annotations.remove(RESIZED);
        attachment.getMetadata().setAnnotations(annotations);
    }

    public static void clear(Attachment attachment) {
        if (attachment == null
                || attachment.getMetadata() == null
                || attachment.getMetadata().getAnnotations() == null) {
            return;
        }
        var annotations = mutableAnnotations(attachment);
        annotations.remove(STATUS);
        annotations.remove(PROVIDER);
        annotations.remove(ORIGINAL_SIZE);
        annotations.remove(SAVED_BYTES);
        annotations.remove(COMPRESSED_AT);
        annotations.remove(RESIZED);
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

    private static Map<String, String> mutableAnnotations(Attachment attachment) {
        Map<String, String> annotations = attachment.getMetadata().getAnnotations();
        return annotations == null ? new HashMap<>() : new HashMap<>(annotations);
    }
}
