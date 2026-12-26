package cc.ryanc.tinyimage.provider;

import java.util.Locale;
import java.util.Set;
import reactor.core.publisher.Mono;

public interface CompressionProvider {

    String id();

    String displayName();

    Set<String> supportedMediaTypes();

    Mono<CompressionResult> compress(CompressionRequest request);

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
