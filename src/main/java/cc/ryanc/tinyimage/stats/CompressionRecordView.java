package cc.ryanc.tinyimage.stats;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

public record CompressionRecordView(
        @Schema(nullable = true) @Nullable String recordName,
        @Schema(nullable = true) @Nullable String attachmentName,
        @Schema(nullable = true) @Nullable String displayName,
        @Schema(nullable = true) @Nullable String permalink,
        @Schema(nullable = true) @Nullable String mediaType,
        @Schema(requiredMode = REQUIRED) String provider,
        @Schema(requiredMode = REQUIRED) String status,
        @Schema(requiredMode = REQUIRED) long originalSize,
        @Schema(requiredMode = REQUIRED) long compressedSize,
        @Schema(requiredMode = REQUIRED) long savedBytes,
        @Schema(requiredMode = REQUIRED) double savedPercent,
        @Schema(nullable = true) @Nullable Integer originalWidth,
        @Schema(nullable = true) @Nullable Integer originalHeight,
        @Schema(nullable = true) @Nullable Integer compressedWidth,
        @Schema(nullable = true) @Nullable Integer compressedHeight,
        @Schema(requiredMode = REQUIRED) boolean resized,
        @Schema(nullable = true) @Nullable Integer usageCount,
        @Schema(nullable = true) @Nullable String usageMonth,
        @Schema(nullable = true) @Nullable String errorCode,
        @Schema(nullable = true) @Nullable String errorMessage,
        @Schema(nullable = true) @Nullable Instant queuedAt,
        @Schema(nullable = true) @Nullable Instant startedAt,
        @Schema(nullable = true) @Nullable Instant finishedAt,
        @Schema(nullable = true) @Nullable Long durationMs,
        @Schema(requiredMode = REQUIRED) boolean backupAvailable,
        @Schema(nullable = true) @Nullable Long backupSize,
        @Schema(nullable = true) @Nullable Instant backupCreatedAt,
        @Schema(nullable = true) @Nullable Instant restoredAt) {}
