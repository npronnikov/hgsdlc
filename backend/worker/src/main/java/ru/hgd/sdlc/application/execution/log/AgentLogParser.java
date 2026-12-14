package ru.hgd.sdlc.application.execution.log;

public interface AgentLogParser {
    boolean supports(String codingAgent);

    String parseChunk(String rawChunk);
}
