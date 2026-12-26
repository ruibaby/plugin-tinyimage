package cc.ryanc.tinyimage.config;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum ConfigurationStatus {
    READY("ready"),
    NOT_CONFIGURED("not_configured"),
    SECRET_MISSING("secret_missing"),
    SECRET_INVALID("secret_invalid"),
    SECRET_READ_FAILED("secret_read_failed"),
    INVALID_CONFIG("invalid_config"),
    PROVIDER_UNAVAILABLE("provider_unavailable");

    private final String code;

    public boolean isReady() {
        return this == READY;
    }
}
