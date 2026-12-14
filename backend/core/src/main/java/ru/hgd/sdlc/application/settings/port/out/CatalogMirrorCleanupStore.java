package ru.hgd.sdlc.application.settings.port.out;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;

import java.util.Optional;
import java.util.UUID;

public interface CatalogMirrorCleanupStore {
    record Owner(Identity identity, String workspaceRoot, State state) {}

    /** Serializes with the one-time owner claim, then holds the owner registration through settings commit. */
    Optional<Owner> lockOwner();

    Optional<Owner> findOwner();

    /** An unspecified key tests every mirror. Older jobs without a key can refer to any mirror. */
    boolean hasUnresolvedPublication(String repoKey);

    /** Tests the current attempt for each publication request before changing the catalog destination. */
    boolean hasUnresolvedCatalogPublication();

    boolean hasUnresolvedCatalogPublicationForRequest(UUID requestId);

    boolean hasUnresolvedCatalogPublicationForProvider(UUID providerId);
}
