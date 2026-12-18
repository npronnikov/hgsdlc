package ru.hgd.sdlc.application.externalgate.port.out;

import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;

/** The Integration module owns mutations; other domains use ExternalAdapterRuntimeQueries. */
public interface ExternalAdapterConfigRepository extends ExternalAdapterRuntimeQueries {
    ExternalAdapterConfigEntity save(ExternalAdapterConfigEntity entity);

    void deleteById(String id);
}
