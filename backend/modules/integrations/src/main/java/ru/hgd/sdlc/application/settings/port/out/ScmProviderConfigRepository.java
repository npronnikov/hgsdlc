package ru.hgd.sdlc.application.settings.port.out;

import ru.hgd.sdlc.domain.settings.ScmProviderConfig;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ScmProviderConfigRepository {
    List<ScmProviderConfig> findAllByOrderByNameAsc();

    Optional<ScmProviderConfig> findById(UUID id);

    /** Fetch the current metadata from the database, bypassing cached entity state. */
    Optional<ScmProviderConfig> findCurrentById(UUID id);

    Optional<ScmProviderConfig> findByNameIgnoreCase(String name);

    ScmProviderConfig saveAndFlush(ScmProviderConfig provider);

    void delete(ScmProviderConfig provider);
}
