package cc.ryanc.tinyimage.extension;

import java.time.Instant;
import lombok.Data;
import lombok.EqualsAndHashCode;
import org.jspecify.annotations.Nullable;
import run.halo.app.extension.AbstractExtension;
import run.halo.app.extension.GVK;

@Data
@EqualsAndHashCode(callSuper = true)
@GVK(
        group = "tinyimage.halo.run",
        version = "v1alpha1",
        kind = "CompressionRecord",
        plural = "compressionrecords",
        singular = "compressionrecord")
public class CompressionRecord extends AbstractExtension {

    public static final String INDEX_ATTACHMENT_NAME = "spec.attachmentName";
    public static final String INDEX_DISPLAY_NAME = "spec.displayName";
    public static final String INDEX_PROVIDER = "spec.provider";
    public static final String INDEX_STATUS = "spec.status";
    public static final String INDEX_USAGE_MONTH = "spec.usageMonth";
    public static final String INDEX_SORT_TIME = "spec.sortTime";
    public static final String INDEX_BACKUP_AVAILABLE = "spec.backupAvailable";

    private CompressionRecordSpec spec;

    @Nullable
    public Instant resolveSortTime() {
        if (spec != null) {
            Instant latest = null;
            if (spec.getRestoredAt() != null) {
                latest = spec.getRestoredAt();
            }
            if (spec.getFinishedAt() != null
                    && (latest == null || spec.getFinishedAt().isAfter(latest))) {
                latest = spec.getFinishedAt();
            }
            if (latest != null) {
                return latest;
            }
            if (spec.getStartedAt() != null) {
                return spec.getStartedAt();
            }
            if (spec.getQueuedAt() != null) {
                return spec.getQueuedAt();
            }
        }
        return getMetadata() == null ? null : getMetadata().getCreationTimestamp();
    }

    @Data
    public static class CompressionRecordSpec {

        private String attachmentName;

        private String displayName;

        private String permalink;

        private String mediaType;

        private String provider;

        private CompressionStatus status;

        private Long originalSize;

        private Long compressedSize;

        private Long savedBytes;

        private Integer originalWidth;

        private Integer originalHeight;

        private Integer compressedWidth;

        private Integer compressedHeight;

        private Boolean resized;

        private Integer usageCount;

        private String usageMonth;

        private String errorCode;

        private String errorMessage;

        private Instant queuedAt;

        private Instant startedAt;

        private Instant finishedAt;

        private Long durationMs;

        private String backupFileName;

        private Long backupSize;

        private Instant backupCreatedAt;

        private Instant restoredAt;
    }
}
