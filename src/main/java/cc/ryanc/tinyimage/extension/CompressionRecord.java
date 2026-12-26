package cc.ryanc.tinyimage.extension;

import java.time.Instant;
import lombok.Data;
import lombok.EqualsAndHashCode;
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

    private CompressionRecordSpec spec;

    @Data
    public static class CompressionRecordSpec {

        private String attachmentName;

        private String displayName;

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

        private Integer usageCount;

        private String usageMonth;

        private String errorCode;

        private String errorMessage;

        private Instant queuedAt;

        private Instant startedAt;

        private Instant finishedAt;

        private Long durationMs;
    }
}
