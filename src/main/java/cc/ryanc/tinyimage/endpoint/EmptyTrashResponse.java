package cc.ryanc.tinyimage.endpoint;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;

public record EmptyTrashResponse(
        @Schema(requiredMode = REQUIRED) long deletedCount,
        @Schema(requiredMode = REQUIRED) long freedBytes) {}
