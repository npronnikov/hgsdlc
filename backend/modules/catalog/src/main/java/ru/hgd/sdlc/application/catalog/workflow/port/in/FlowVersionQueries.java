package ru.hgd.sdlc.application.catalog.workflow.port.in;

import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import java.util.Optional;

/** Catalog-owned content read contract for runtime snapshots and preflight. Values are detached from persistence. */
public interface FlowVersionQueries {
    Optional<FlowVersion> findFirstByCanonicalName(String canonicalName);
}
