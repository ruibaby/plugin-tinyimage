package cc.ryanc.tinyimage.provider;

import cc.ryanc.tinyimage.config.ConfigurationStatus;
import cc.ryanc.tinyimage.config.TinyImageSettingsService;

public record ProviderHealth(ConfigurationStatus status, String message) {

    public static ProviderHealth ready() {
        return new ProviderHealth(ConfigurationStatus.READY, "");
    }

    public static ProviderHealth of(ConfigurationStatus status) {
        return new ProviderHealth(status, TinyImageSettingsService.defaultMessageFor(status));
    }

    public static ProviderHealth of(ConfigurationStatus status, String message) {
        return new ProviderHealth(status, message);
    }

    public boolean isReady() {
        return status != null && status.isReady();
    }
}
