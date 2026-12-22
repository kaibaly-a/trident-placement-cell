package com.trident.placement.storage;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Set;

/**
 * Fails fast with a clear message when {@code app.storage.provider} names a provider that has
 * not been implemented yet (for example "azure" before the college approves cloud storage).
 */
@Component
public class StorageProviderGuard {

    private static final Set<String> IMPLEMENTED = Set.of("local");

    public StorageProviderGuard(@Value("${app.storage.provider:local}") String provider) {
        String p = provider == null ? "" : provider.trim().toLowerCase(Locale.ROOT);
        if (!IMPLEMENTED.contains(p)) {
            throw new IllegalStateException("app.storage.provider='" + provider + "' is not implemented. "
                    + "Only 'local' is available until a cloud provider is approved and added.");
        }
    }
}
