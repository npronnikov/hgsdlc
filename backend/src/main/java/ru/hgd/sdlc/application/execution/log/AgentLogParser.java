package ru.hgd.sdlc.application.execution.log;

import ru.hgd.sdlc.application.settings.CodingAgentCatalogProperties.EventFormat;

public interface AgentLogParser {
    default EventFormat format() {
        return EventFormat.PLAIN;
    }

    String parseChunk(String rawChunk);
}
