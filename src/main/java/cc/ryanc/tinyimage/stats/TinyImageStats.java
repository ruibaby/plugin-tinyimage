package cc.ryanc.tinyimage.stats;

import java.time.Instant;
import java.util.List;

public record TinyImageStats(
        String providerId,
        String providerName,
        boolean configured,
        String configurationCode,
        boolean autoCompress,
        int maxConcurrency,
        List<String> supportedMediaTypes,
        long totalOperations,
        long compressedCount,
        long skippedCount,
        long failedCount,
        long processingCount,
        long savedBytes,
        long compressedOriginalBytes,
        double averageSavedPercent,
        long monthUsageCount,
        String usageMonth,
        Instant generatedAt,
        List<CompressionRecordView> records) {}
