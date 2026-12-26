package cc.ryanc.tinyimage.provider;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

public record ConnectionTestResult(
        @Schema(requiredMode = REQUIRED) String providerId,
        @Schema(requiredMode = REQUIRED) String providerName,
        @Schema(requiredMode = REQUIRED) boolean ok,
        @Schema(requiredMode = REQUIRED) String code,
        @Schema(requiredMode = REQUIRED) String message,
        @Schema(nullable = true) @Nullable Integer usageCount,
        @Schema(nullable = true) @Nullable String usageMonth,
        @Schema(nullable = true) @Nullable Integer monthlyQuotaLimit) {

    public static ConnectionTestResult unsupported(String providerId, String providerName) {
        return new ConnectionTestResult(providerId, providerName, true, "unsupported", "当前平台无需连接测试", null, null, null);
    }
}
