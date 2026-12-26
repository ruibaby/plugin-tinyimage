package cc.ryanc.tinyimage.endpoint;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;

public record CompressAttachmentsResponse(
        @Schema(requiredMode = REQUIRED) boolean scanAll,
        @Schema(requiredMode = REQUIRED) int total,
        @Schema(requiredMode = REQUIRED) int queued,
        @Schema(requiredMode = REQUIRED) int skipped,
        @Schema(requiredMode = REQUIRED) int unsupported,
        @Schema(requiredMode = REQUIRED) int notFound) {}
