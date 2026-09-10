package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;

import java.util.List;

public interface CodingAgentModelCatalogPort {
    List<AcpModelInfo> loadModels(String codingAgent);

    default void invalidateModels(String codingAgent) {
    }

    default void invalidateAllModels() {
    }
}
