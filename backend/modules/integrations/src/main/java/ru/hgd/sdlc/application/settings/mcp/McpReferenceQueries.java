package ru.hgd.sdlc.application.settings.mcp;

import java.util.Optional;

/** Catalog validation only needs global reference existence and enabled state, never the stored config or secrets. */
public interface McpReferenceQueries {
    Optional<Boolean> findGlobalEnabled(String name);
}
