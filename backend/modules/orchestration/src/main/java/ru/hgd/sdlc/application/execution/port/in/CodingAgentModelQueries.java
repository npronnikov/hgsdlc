package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;

import java.util.List;

/** Reads models available for a coding agent. */
public interface CodingAgentModelQueries {
    List<AcpModelInfo> loadModels(String codingAgent);
}
