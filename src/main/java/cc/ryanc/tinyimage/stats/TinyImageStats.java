package cc.ryanc.tinyimage.stats;

import cc.ryanc.tinyimage.provider.ProviderCapabilities;
import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;

public record TinyImageStats(
        String providerId,
        String providerName,
        boolean configured,
        String configurationCode,
        String configurationMessage,
        @Nullable ProviderCapabilities capabilities,
        List<ProviderSummary> availableProviders,
        boolean autoCompress,
        boolean backupOriginal,
        int backupRetentionDays,
        int maxConcurrency,
        long minFileSizeKb,
        List<String> enabledMediaTypes,
        List<String> excludedPolicyNames,
        List<String> excludedGroupNames,
        boolean resizeEnabled,
        @Nullable Integer maxWidth,
        @Nullable Integer maxHeight,
        List<String> preserveMetadata,
        List<String> supportedMediaTypes,
        long totalOperations,
        long compressedCount,
        long skippedCount,
        long failedCount,
        long restoredCount,
        long processingCount,
        long queuedCount,
        long runningCount,
        long backupCount,
        long backupTotalBytes,
        long eligibleLibraryCount,
        long optimizedLibraryCount,
        long unprocessedLibraryCount,
        long savedBytes,
        long compressedOriginalBytes,
        double averageSavedPercent,
        List<FormatBreakdown> formatBreakdown,
        long monthUsageCount,
        @Nullable Integer monthlyQuotaLimit,
        String usageMonth,
        @Nullable String queueHaltedCode,
        @Nullable String queueHaltedMessage,
        Instant generatedAt,
        List<CompressionRecordView> records) {

    public record ProviderSummary(String id, String displayName, ProviderCapabilities capabilities) {}

    public record FormatBreakdown(
            String mediaType, long count, long originalBytes, long savedBytes, double savedPercent) {}
}
