package cc.ryanc.tinyimage.provider;

import org.jspecify.annotations.Nullable;

public record ConnectionTestResult(
        String providerId,
        String providerName,
        boolean ok,
        String code,
        String message,
        @Nullable Integer usageCount,
        @Nullable String usageMonth,
        @Nullable Integer monthlyQuotaLimit) {

    public static ConnectionTestResult unsupported(String providerId, String providerName) {
        return new ConnectionTestResult(providerId, providerName, true, "unsupported", "当前平台无需连接测试", null, null, null);
    }
}
