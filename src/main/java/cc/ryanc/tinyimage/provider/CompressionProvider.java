package cc.ryanc.tinyimage.provider;

import java.util.Locale;
import java.util.Set;
import org.pf4j.ExtensionPoint;
import reactor.core.publisher.Mono;

public interface CompressionProvider extends ExtensionPoint {

    String id();

    String displayName();

    String settingGroup();

    ProviderCapabilities capabilities();

    Mono<ProviderHealth> checkConfiguration();

    Mono<CompressionResult> compress(CompressionRequest request);

    default Mono<ConnectionTestResult> testConnection() {
        return Mono.just(ConnectionTestResult.unsupported(id(), displayName()));
    }

    default Mono<Integer> monthlyQuotaLimit() {
        return Mono.empty();
    }

    default Set<String> supportedMediaTypes() {
        return capabilities().supportedMediaTypes();
    }

    default long maxInputSizeBytes() {
        return capabilities().maxInputSizeBytes();
    }

    default boolean supports(String mediaType) {
        return mediaType != null && supportedMediaTypes().contains(normalizeMediaType(mediaType));
    }

    static String normalizeMediaType(String mediaType) {
        if (mediaType == null) {
            return "";
        }
        var normalized = mediaType;
        var separator = normalized.indexOf(';');
        if (separator >= 0) {
            normalized = normalized.substring(0, separator);
        }
        return normalized.trim().toLowerCase(Locale.ROOT);
    }
}
