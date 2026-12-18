package ru.hgd.sdlc.application.settings.port.out;

import java.util.UUID;

public interface CatalogPublicationStateStore {
    boolean hasUnresolvedCatalogPublication();

    boolean hasUnresolvedCatalogPublicationForRequest(UUID requestId);

    boolean hasUnresolvedCatalogPublicationForProvider(UUID providerId);
}
