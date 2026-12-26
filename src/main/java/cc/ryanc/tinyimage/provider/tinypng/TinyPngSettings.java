package cc.ryanc.tinyimage.provider.tinypng;

import lombok.Data;
import org.jspecify.annotations.Nullable;

@Data
public class TinyPngSettings {

    public static final String SETTING_GROUP = "tinypng";

    public static final String API_KEY_FIELD = "apiKey";

    public static final int DEFAULT_MONTHLY_QUOTA_LIMIT = 500;

    @Nullable
    private String apiKeySecretName;

    @Nullable
    private Integer monthlyQuotaLimit = DEFAULT_MONTHLY_QUOTA_LIMIT;

    public Integer normalizedMonthlyQuotaLimit() {
        if (monthlyQuotaLimit == null) {
            return DEFAULT_MONTHLY_QUOTA_LIMIT;
        }
        return monthlyQuotaLimit <= 0 ? null : monthlyQuotaLimit;
    }
}
