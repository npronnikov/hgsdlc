package ru.hgd.sdlc.application.catalog.skill.port.in;

import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.skill.SkillFileEntity;
import java.util.Optional;
import java.util.List;
import java.util.UUID;

/** Catalog-owned content read contract for runtime snapshots and preflight. Values are detached from persistence. */
public interface SkillVersionQueries {
    Optional<SkillVersion> findFirstByCanonicalName(String canonicalName);
    List<SkillFileEntity> findBySkillVersionIdOrderByPathAsc(UUID skillVersionId);
}
