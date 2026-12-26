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

    public static final List<String> DEFAULT_PRESERVE_METADATA = List.of("copyright", "creation", "location");

    public static final int DEFAULT_BACKUP_RETENTION_DAYS = 30;

    private String provider = "tinypng";

    private boolean autoCompress = true;

    private boolean backupOriginal = true;

    private int backupRetentionDays = DEFAULT_BACKUP_RETENTION_DAYS;

    private int maxConcurrency = 2;

    private List<String> enabledMediaTypes = DEFAULT_MEDIA_TYPES;

    private long minFileSizeKb = 0;

    private List<String> excludedPolicyNames = List.of();

    private List<String> excludedGroupNames = List.of();

    private boolean resizeEnabled = false;

    @Nullable
    private Integer maxWidth = 2048;

    @Nullable
    private Integer maxHeight = 2048;

    private List<String> preserveMetadata = DEFAULT_PRESERVE_METADATA;

    public long minFileSizeBytes() {
        return Math.max(0L, minFileSizeKb) * 1024L;
    }

    public boolean isMediaTypeEnabled(@Nullable String mediaType) {
        var normalized = CompressionProvider.normalizeMediaType(mediaType);
        if (normalized.isEmpty()) {
            return false;
        }
        return normalizedMediaTypes().contains(normalized);
    }

    public Set<String> normalizedMediaTypes() {
        List<String> source = enabledMediaTypes == null ? DEFAULT_MEDIA_TYPES : enabledMediaTypes;
        if (source.isEmpty()) {
            return Set.of();
        }
        return source.stream()
                .map(CompressionProvider::normalizeMediaType)
                .filter(type -> !type.isEmpty())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    public Set<String> normalizedExcludedPolicyNames() {
        return normalizeNameList(excludedPolicyNames);
    }

    public Set<String> normalizedExcludedGroupNames() {
        return normalizeNameList(excludedGroupNames);
    }

    public boolean isPolicyExcluded(@Nullable String policyName) {
        if (policyName == null || policyName.isBlank()) {
            return false;
        }
        return normalizedExcludedPolicyNames().contains(policyName.trim());
    }

    public boolean isGroupExcluded(@Nullable String groupName) {
        if (groupName == null || groupName.isBlank()) {
            return false;
        }
        return normalizedExcludedGroupNames().contains(groupName.trim());
    }

    private static Set<String> normalizeNameList(@Nullable List<String> names) {
        if (names == null || names.isEmpty()) {
            return Set.of();
        }
        return names.stream()
                .filter(item -> item != null && !item.isBlank())
                .map(String::trim)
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
        settings.setBackupOriginal(true);
        settings.setBackupRetentionDays(DEFAULT_BACKUP_RETENTION_DAYS);
        settings.setMaxConcurrency(2);
        settings.setEnabledMediaTypes(DEFAULT_MEDIA_TYPES);
        settings.setMinFileSizeKb(0);
        settings.setExcludedPolicyNames(List.of());
        settings.setExcludedGroupNames(List.of());
        settings.setResizeEnabled(false);
        settings.setPreserveMetadata(DEFAULT_PRESERVE_METADATA);
        return settings;
    }
}
