package cc.ryanc.tinyimage.config;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Mono;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.extension.Secret;

@Slf4j
@Component
@RequiredArgsConstructor
public class SecretValueReader {

    private final ReactiveExtensionClient client;

    public Mono<SecretLookup> read(@Nullable String secretName, String key) {
        if (!StringUtils.hasText(secretName)) {
            return Mono.just(new SecretLookup(null, ConfigurationStatus.NOT_CONFIGURED));
        }
        var trimmedName = secretName.trim();
        return client.fetch(Secret.class, trimmedName)
                .map(secret -> {
                    var value = extractValue(secret, key);
                    if (!StringUtils.hasText(value)) {
                        return new SecretLookup(null, ConfigurationStatus.SECRET_INVALID);
                    }
                    return new SecretLookup(value, ConfigurationStatus.READY);
                })
                .defaultIfEmpty(new SecretLookup(null, ConfigurationStatus.SECRET_MISSING))
                .onErrorResume(error -> {
                    log.warn(
                            "Failed to read secret {}: {}",
                            trimmedName,
                            error.getClass().getSimpleName());
                    return Mono.just(new SecretLookup(null, ConfigurationStatus.SECRET_READ_FAILED));
                });
    }

    @Nullable
    private static String extractValue(Secret secret, String key) {
        Map<String, String> stringData = secret.getStringData();
        if (stringData != null) {
            var value = stringData.get(key);
            if (StringUtils.hasText(value)) {
                return value.trim();
            }
        }
        Map<String, byte[]> data = secret.getData();
        if (data == null) {
            return null;
        }
        byte[] bytes = data.get(key);
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        var value = new String(bytes, StandardCharsets.UTF_8).trim();
        return StringUtils.hasText(value) ? value : null;
    }

    public record SecretLookup(@Nullable String value, ConfigurationStatus status) {
        public boolean isReady() {
            return status.isReady() && StringUtils.hasText(value);
        }
    }
}
