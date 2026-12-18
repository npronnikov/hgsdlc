package ru.hgd.sdlc.application.settings.port.out;

import java.util.UUID;

/** Cross-domain coordination of catalog destination and project references in the provider transaction. */
public interface ScmProviderLifecycle {
    void lockDestinationSettings();

    void requireDestinationChangeAllowed(UUID providerId);

    void detachProvider(UUID providerId, String actorId);
}
