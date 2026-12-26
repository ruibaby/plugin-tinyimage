package cc.ryanc.tinyimage.provider;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.Set;

public record ProviderCapabilities(
        @Schema(requiredMode = REQUIRED) Set<String> supportedMediaTypes,
        @Schema(requiredMode = REQUIRED) long maxInputSizeBytes,
        @Schema(requiredMode = REQUIRED) boolean supportsResize,
        @Schema(requiredMode = REQUIRED) boolean supportsPreserveMetadata,
        @Schema(requiredMode = REQUIRED) boolean supportsConnectionTest,
        @Schema(requiredMode = REQUIRED) boolean tracksMonthlyQuota) {}
