package cc.ryanc.tinyimage.provider;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import run.halo.app.plugin.extensionpoint.ExtensionGetter;

@Component
public class CompressionProviderRegistry {

    private final List<CompressionProvider> builtInProviders;

    private final ObjectProvider<ExtensionGetter> extensionGetterProvider;

    @Autowired
    public CompressionProviderRegistry(
            List<CompressionProvider> providers, ObjectProvider<ExtensionGetter> extensionGetterProvider) {
        this.builtInProviders = List.copyOf(providers);
        this.extensionGetterProvider = extensionGetterProvider;
    }

    public CompressionProviderRegistry(List<CompressionProvider> providers) {
        this.builtInProviders = List.copyOf(providers);
        this.extensionGetterProvider = null;
    }

    public Optional<CompressionProvider> find(String providerId) {
        if (providerId == null || providerId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(resolveAll().get(providerId.trim()));
    }

    public Collection<CompressionProvider> all() {
        return resolveAll().values();
    }

    public Optional<CompressionProvider> defaultProvider() {
        return all().stream().findFirst();
    }

    private Map<String, CompressionProvider> resolveAll() {
        var resolved = new LinkedHashMap<String, CompressionProvider>();
        for (var provider : builtInProviders) {
            resolved.put(provider.id(), provider);
        }
        var getter = extensionGetterProvider == null ? null : extensionGetterProvider.getIfAvailable();
        if (getter != null) {
            for (var external : getter.getExtensionList(CompressionProvider.class)) {
                resolved.putIfAbsent(external.id(), external);
            }
        }
        return Collections.unmodifiableMap(resolved);
    }
}
