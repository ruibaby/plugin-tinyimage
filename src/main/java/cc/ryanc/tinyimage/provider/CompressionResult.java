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
        @Nullable Integer usageCount,
        @Nullable String usageMonth) {

    public boolean improved() {
        return compressedFile != null && compressedSize > 0 && compressedSize < originalSize;
    }
}
