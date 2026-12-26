package cc.ryanc.tinyimage.config;

import cc.ryanc.tinyimage.provider.CompressionOptions;
import cc.ryanc.tinyimage.provider.CompressionProvider;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.Data;
import org.jspecify.annotations.Nullable;

@Data
public class TinyImageSettings {

    public static final List<String> DEFAULT_MEDIA_TYPES = List.of("image/png", "image/jpeg", "image/webp");

    private String provider = "tinypng";

    /**
     * Legacy setting location kept for seamless upgrade fallback from earlier versions where TinyPNG's API key secret
     * lived under the {@code basic} group.
     */
    @Nullable
    private String apiKeySecretName;

    private boolean autoCompress = true;

    private int maxConcurrency = 2;

    private List<String> enabledMediaTypes = DEFAULT_MEDIA_TYPES;

    private long minFileSizeKb = 0;

    private boolean resizeEnabled = false;

    @Nullable
    private Integer maxWidth = 2048;

    @Nullable
    private Integer maxHeight = 2048;

    private List<String> preserveMetadata = List.of();

    public long minFileSizeBytes() {
        return Math.max(0L, minFileSizeKb) * 1024L;
    }

    public boolean isMediaTypeEnabled(@Nullable String mediaType) {
        if (enabledMediaTypes == null || enabledMediaTypes.isEmpty()) {
            return true;
        }
        var normalized = CompressionProvider.normalizeMediaType(mediaType);
        return enabledMediaTypes.contains(normalized);
    }

    public Set<String> normalizedMediaTypes() {
        if (enabledMediaTypes == null || enabledMediaTypes.isEmpty()) {
            return Set.of();
        }
        return enabledMediaTypes.stream()
                .map(CompressionProvider::normalizeMediaType)
                .filter(type -> !type.isEmpty())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    public CompressionOptions toCompressionOptions() {
        Integer width = resizeEnabled && maxWidth != null && maxWidth > 0 ? maxWidth : null;
        Integer height = resizeEnabled && maxHeight != null && maxHeight > 0 ? maxHeight : null;
        boolean effectiveResize = resizeEnabled && (width != null || height != null);
        Set<String> metadata = preserveMetadata == null
                ? Set.of()
                : preserveMetadata.stream()
                        .filter(item -> item != null && !item.isBlank())
                        .map(item -> item.trim().toLowerCase(java.util.Locale.ROOT))
                        .collect(Collectors.toCollection(LinkedHashSet::new));
        return new CompressionOptions(effectiveResize, width, height, Set.copyOf(metadata));
    }

    public static TinyImageSettings failClosedDefaults() {
        var settings = new TinyImageSettings();
        settings.setAutoCompress(false);
        settings.setMaxConcurrency(2);
        settings.setEnabledMediaTypes(DEFAULT_MEDIA_TYPES);
        settings.setMinFileSizeKb(0);
        settings.setResizeEnabled(false);
        settings.setPreserveMetadata(List.of());
        return settings;
    }
}
