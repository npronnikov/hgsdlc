package ru.hgd.sdlc.application.settings;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.settings.port.out.CatalogMirrorCleanupStore;

import java.util.UUID;

@Component
@RequiredArgsConstructor
public class CatalogDestinationChangeGuard {
    private final CatalogMirrorCleanupStore state;

    void requireChangeAllowed() {
        if (state.hasUnresolvedCatalogPublication()) {
            throw new CatalogPrPendingException();
        }
    }

    void requireProviderChangeAllowed(UUID providerId, boolean selectedForCatalog) {
        if (selectedForCatalog) {
            requireChangeAllowed();
        } else if (state.hasUnresolvedCatalogPublicationForProvider(providerId)) {
            throw new CatalogPrPendingException();
        }
    }
}
