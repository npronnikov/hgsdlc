package ru.hgd.sdlc.adapters.plugin.agent.usage;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.usage.AgentTokenUsageParseRequest;
import ru.hgd.sdlc.application.execution.usage.AgentTokenUsageParseResult;
import ru.hgd.sdlc.application.execution.usage.AgentTokenUsageParser;
import ru.hgd.sdlc.application.settings.CodingAgentCatalogProperties.EventFormat;
import ru.hgd.sdlc.domain.execution.TokenUsage;

import java.util.List;

@Component
public class FallbackTokenUsageParser implements AgentTokenUsageParser {
    @Override
    public EventFormat format() {
        return EventFormat.PLAIN;
    }

    @Override
    public AgentTokenUsageParseResult parse(AgentTokenUsageParseRequest request) {
        return new AgentTokenUsageParseResult(
                TokenUsage.unknown(),
                "unavailable",
                List.of("No token usage parser available for agent: " + request.codingAgent())
        );
    }
}
