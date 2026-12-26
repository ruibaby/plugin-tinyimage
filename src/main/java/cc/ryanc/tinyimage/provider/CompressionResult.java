package cc.ryanc.tinyimage.provider;

import java.nio.file.Path;
import org.jspecify.annotations.Nullable;

public record CompressionResult(
        String providerId,
        @Nullable Path compressedFile,
        String mediaType,
        long originalSize,
        long compressedSize,
        @Nullable Integer originalWidth,
        @Nullable Integer originalHeight,
        @Nullable Integer compressedWidth,
        @Nullable Integer compressedHeight,
        @Nullable ProviderQuota quota,
        boolean resized) {

    public CompressionResult(
            String providerId,
            @Nullable Path compressedFile,
            String mediaType,
            long originalSize,
            long compressedSize,
            @Nullable Integer originalWidth,
            @Nullable Integer originalHeight,
            @Nullable Integer compressedWidth,
            @Nullable Integer compressedHeight,
            @Nullable Integer usageCount,
            @Nullable String usageMonth) {
        this(
                providerId,
                compressedFile,
                mediaType,
                originalSize,
                compressedSize,
                originalWidth,
                originalHeight,
                compressedWidth,
                compressedHeight,
                usageCount != null || usageMonth != null ? new ProviderQuota(usageCount, usageMonth, null) : null,
                false);
    }

    public boolean improved() {
        return compressedFile != null && compressedSize > 0 && (compressedSize < originalSize || resized);
    }

    @Nullable
    public Integer usageCount() {
        return quota == null ? null : quota.usageCount();
    }

    @Nullable
    public String usageMonth() {
        return quota == null ? null : quota.usageMonth();
    }
}
