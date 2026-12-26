package cc.ryanc.tinyimage.provider;

import java.util.Set;
import org.jspecify.annotations.Nullable;

public record CompressionOptions(
        boolean resizeEnabled,
        @Nullable Integer maxWidth,
        @Nullable Integer maxHeight,
        Set<String> preserveMetadata) {

    public static CompressionOptions defaults() {
        return new CompressionOptions(false, null, null, Set.of());
    }

    public boolean hasResizeBounds() {
        return resizeEnabled && ((maxWidth != null && maxWidth > 0) || (maxHeight != null && maxHeight > 0));
    }

    public boolean hasPreserveMetadata() {
        return preserveMetadata != null && !preserveMetadata.isEmpty();
    }
}
