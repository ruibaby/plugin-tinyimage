package cc.ryanc.tinyimage.endpoint;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;

public record CancelJobsResponse(
        @Schema(requiredMode = REQUIRED) int cancelled,
        @Schema(requiredMode = REQUIRED) int running) {}
