package ru.hgd.sdlc.application.execution.usage;

public interface AgentTokenUsageParser {
    boolean supports(String codingAgent);

    AgentTokenUsageParseResult parse(AgentTokenUsageParseRequest request);
}
