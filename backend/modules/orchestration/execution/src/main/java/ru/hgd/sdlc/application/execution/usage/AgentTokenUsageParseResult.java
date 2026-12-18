package ru.hgd.sdlc.application.execution.usage;

import ru.hgd.sdlc.domain.execution.TokenUsage;

import java.util.List;

public record AgentTokenUsageParseResult(
        TokenUsage usage,
        String source,
        List<String> warnings
) {
    public AgentTokenUsageParseResult {
        usage = usage == null ? TokenUsage.unknown() : usage;
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }
}
