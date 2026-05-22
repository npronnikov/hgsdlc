package ru.hgd.sdlc.application.execution.usage;

public record AgentTokenUsageParseRequest(
        String codingAgent,
        String stdout,
        String stderr,
        Integer exitCode,
        String agentSessionId
) {}
