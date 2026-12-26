package cc.ryanc.tinyimage.endpoint;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

public record TrashActionResponse(
        @Schema(requiredMode = REQUIRED) int total,
        @Schema(requiredMode = REQUIRED) int succeeded,
        @Schema(requiredMode = REQUIRED) int skipped,
        @Schema(requiredMode = REQUIRED) int notFound,
        @Schema(requiredMode = REQUIRED) int failed,
        @Schema(requiredMode = REQUIRED) long bytes,
        @Schema(nullable = true) @Nullable String lastError) {}
