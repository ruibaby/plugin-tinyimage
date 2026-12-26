package cc.ryanc.tinyimage.stats;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import cc.ryanc.tinyimage.provider.ProviderCapabilities;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

public record TinyImageStats(
        @Schema(requiredMode = REQUIRED) String providerId,
        @Schema(requiredMode = REQUIRED) String providerName,
        @Schema(requiredMode = REQUIRED) boolean configured,
        @Schema(requiredMode = REQUIRED) String configurationCode,
        @Schema(requiredMode = REQUIRED) String configurationMessage,
        @Schema(nullable = true) @Nullable ProviderCapabilities capabilities,
        @Schema(requiredMode = REQUIRED) List<ProviderSummary> availableProviders,
        @Schema(requiredMode = REQUIRED) boolean autoCompress,
        @Schema(requiredMode = REQUIRED) boolean backupOriginal,
        @Schema(requiredMode = REQUIRED) int backupRetentionDays,
        @Schema(requiredMode = REQUIRED) int maxConcurrency,
        @Schema(requiredMode = REQUIRED) long minFileSizeKb,
        @Schema(requiredMode = REQUIRED) List<String> enabledMediaTypes,
        @Schema(requiredMode = REQUIRED) List<String> excludedPolicyNames,
        @Schema(requiredMode = REQUIRED) List<String> excludedGroupNames,
        @Schema(requiredMode = REQUIRED) boolean resizeEnabled,
        @Schema(nullable = true) @Nullable Integer maxWidth,
        @Schema(nullable = true) @Nullable Integer maxHeight,
        @Schema(requiredMode = REQUIRED) List<String> preserveMetadata,
        @Schema(requiredMode = REQUIRED) List<String> supportedMediaTypes,
        @Schema(requiredMode = REQUIRED) long totalOperations,
        @Schema(requiredMode = REQUIRED) long compressedCount,
        @Schema(requiredMode = REQUIRED) long skippedCount,
        @Schema(requiredMode = REQUIRED) long failedCount,
        @Schema(requiredMode = REQUIRED) long restoredCount,
        @Schema(requiredMode = REQUIRED) long processingCount,
        @Schema(requiredMode = REQUIRED) long queuedCount,
        @Schema(requiredMode = REQUIRED) long runningCount,
        @Schema(requiredMode = REQUIRED) long backupCount,
        @Schema(requiredMode = REQUIRED) long backupTotalBytes,
        @Schema(requiredMode = REQUIRED) long eligibleLibraryCount,
        @Schema(requiredMode = REQUIRED) long optimizedLibraryCount,
        @Schema(requiredMode = REQUIRED) long unprocessedLibraryCount,
        @Schema(requiredMode = REQUIRED) long savedBytes,
        @Schema(requiredMode = REQUIRED) long compressedOriginalBytes,
        @Schema(requiredMode = REQUIRED) double averageSavedPercent,
        @Schema(requiredMode = REQUIRED) List<FormatBreakdown> formatBreakdown,
        @Schema(requiredMode = REQUIRED) long monthUsageCount,
        @Schema(nullable = true) @Nullable Integer monthlyQuotaLimit,
        @Schema(requiredMode = REQUIRED) String usageMonth,
        @Schema(nullable = true) @Nullable String queueHaltedCode,
        @Schema(nullable = true) @Nullable String queueHaltedMessage,
        @Schema(requiredMode = REQUIRED) Instant generatedAt,
        @Schema(requiredMode = REQUIRED) List<CompressionRecordView> records) {

    public record ProviderSummary(
            @Schema(requiredMode = REQUIRED) String id,
            @Schema(requiredMode = REQUIRED) String displayName,
            @Schema(requiredMode = REQUIRED) ProviderCapabilities capabilities) {}

    public record FormatBreakdown(
            @Schema(requiredMode = REQUIRED) String mediaType,
            @Schema(requiredMode = REQUIRED) long count,
            @Schema(requiredMode = REQUIRED) long originalBytes,
            @Schema(requiredMode = REQUIRED) long savedBytes,
            @Schema(requiredMode = REQUIRED) double savedPercent) {}
}
