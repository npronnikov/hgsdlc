package ru.hgd.sdlc.application.execution.usage;

import ru.hgd.sdlc.application.settings.CodingAgentCatalogProperties.EventFormat;

public interface AgentTokenUsageParser {
    EventFormat format();

    AgentTokenUsageParseResult parse(AgentTokenUsageParseRequest request);
}
