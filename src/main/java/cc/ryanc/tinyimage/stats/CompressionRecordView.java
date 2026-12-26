package cc.ryanc.tinyimage.stats;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

public record CompressionRecordView(
        String recordName,
        String attachmentName,
        @Nullable String displayName,
        @Nullable String mediaType,
        String provider,
        String status,
        long originalSize,
        long compressedSize,
        long savedBytes,
        double savedPercent,
        @Nullable Integer originalWidth,
        @Nullable Integer originalHeight,
        @Nullable Integer compressedWidth,
        @Nullable Integer compressedHeight,
        boolean resized,
        @Nullable Integer usageCount,
        @Nullable String usageMonth,
        @Nullable String errorCode,
        @Nullable String errorMessage,
        @Nullable Instant queuedAt,
        @Nullable Instant startedAt,
        @Nullable Instant finishedAt,
        @Nullable Long durationMs,
        boolean backupAvailable,
        @Nullable Long backupSize,
        @Nullable Instant backupCreatedAt,
        @Nullable Instant restoredAt) {}
