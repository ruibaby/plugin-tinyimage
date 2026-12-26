package cc.ryanc.tinyimage.endpoint;

import org.jspecify.annotations.Nullable;

public record TrashActionResponse(
        int total,
        int succeeded,
        int skipped,
        int notFound,
        int failed,
        long bytes,
        @Nullable String lastError) {}
