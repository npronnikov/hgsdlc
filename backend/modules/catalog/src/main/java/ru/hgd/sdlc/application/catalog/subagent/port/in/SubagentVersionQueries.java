package ru.hgd.sdlc.application.catalog.subagent.port.in;

import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import java.util.Optional;

/** Catalog-owned content read contract for runtime snapshots and preflight. Values are detached from persistence. */
public interface SubagentVersionQueries {
    Optional<SubagentVersion> findFirstByCanonicalName(String canonicalName);
}
