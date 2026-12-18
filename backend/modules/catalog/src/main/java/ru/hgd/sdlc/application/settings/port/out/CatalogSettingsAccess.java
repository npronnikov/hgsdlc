package ru.hgd.sdlc.application.settings.port.out;

import java.util.Optional;
import java.util.UUID;

/** Runtime settings values and the execution revision lock required by Catalog transactions. */
public interface CatalogSettingsAccess {
    void lockCatalogDestination();
    String getCatalogRepoUrl();
    String getCatalogDefaultBranch();
    boolean isCatalogVerifyChecksum();
    Optional<UUID> catalogProviderId();
}
