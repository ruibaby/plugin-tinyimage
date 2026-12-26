package cc.ryanc.tinyimage.provider;

import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Tracks the latest observed monthly quota count per provider in memory so live connection tests and recent
 * compressions update dashboard quota immediately—even when the user switches API keys.
 */
@Component
public class ProviderQuotaTracker {

    private final Map<String, ObservedUsage> latestByProvider = new ConcurrentHashMap<>();

    public void record(String providerId, @Nullable Integer usageCount, @Nullable String usageMonth) {
        if (!StringUtils.hasText(providerId) || usageCount == null || usageCount < 0) {
            return;
        }
        var month = StringUtils.hasText(usageMonth)
                ? usageMonth
                : YearMonth.now(ZoneOffset.UTC).toString();
        latestByProvider.put(providerId, new ObservedUsage(usageCount, month, Instant.now()));
    }

    public Optional<ObservedUsage> latestForMonth(String providerId, String month) {
        var observed = latestByProvider.get(providerId);
        if (observed == null || !month.equals(observed.usageMonth())) {
            return Optional.empty();
        }
        return Optional.of(observed);
    }

    public void clear(String providerId) {
        if (StringUtils.hasText(providerId)) {
            latestByProvider.remove(providerId);
        }
    }

    public record ObservedUsage(int usageCount, String usageMonth, Instant observedAt) {}
}
