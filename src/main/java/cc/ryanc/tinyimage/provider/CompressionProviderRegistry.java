package cc.ryanc.tinyimage.provider;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

@Component
public class CompressionProviderRegistry {

    private final Map<String, CompressionProvider> providers;

    public CompressionProviderRegistry(List<CompressionProvider> providers) {
        var sorted = new LinkedHashMap<String, CompressionProvider>();
        providers.forEach(provider -> sorted.put(provider.id(), provider));
        this.providers = Collections.unmodifiableMap(sorted);
    }

    public Optional<CompressionProvider> find(String providerId) {
        if (providerId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(providers.get(providerId));
    }

    public Collection<CompressionProvider> all() {
        return providers.values();
    }
}
