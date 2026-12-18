package ru.hgd.sdlc.application.settings.port.out;

import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import java.util.UUID;

/** Resolve configured SCM credentials through the Integration-owned provider reader. */
public interface CatalogScmProviderLookup {
    ScmProviderConfig resolveRequired();
    ScmProviderConfig resolveRequired(UUID providerId);
}
