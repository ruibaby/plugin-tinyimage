package cc.ryanc.tinyimage.provider;

import org.jspecify.annotations.Nullable;

public record ProviderQuota(
        @Nullable Integer usageCount,
        @Nullable String usageMonth,
        @Nullable Integer monthlyLimit) {}
