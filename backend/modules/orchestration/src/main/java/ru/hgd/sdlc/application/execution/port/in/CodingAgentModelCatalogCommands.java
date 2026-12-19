package ru.hgd.sdlc.application.execution.port.in;

/** Invalidates the agent catalog within the calling settings transaction. */
public interface CodingAgentModelCatalogCommands {
    void clearConfiguration(String codingAgent);
}
