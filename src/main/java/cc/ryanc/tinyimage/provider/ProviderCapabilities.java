package cc.ryanc.tinyimage.provider;

import java.util.Set;

public record ProviderCapabilities(
        Set<String> supportedMediaTypes,
        long maxInputSizeBytes,
        boolean supportsResize,
        boolean supportsPreserveMetadata,
        boolean supportsConnectionTest,
        boolean tracksMonthlyQuota) {}
