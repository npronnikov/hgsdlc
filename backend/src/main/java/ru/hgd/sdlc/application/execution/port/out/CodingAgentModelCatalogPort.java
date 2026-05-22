package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;

import java.util.List;
import java.util.Optional;

public interface CodingAgentModelCatalogPort {
    List<AcpModelInfo> loadModels(String codingAgent);

    default Optional<List<AcpModelInfo>> refreshModelsIfDue(String codingAgent) {
        return Optional.empty();
    }

    default void invalidateModels(String codingAgent) {
    }

    default void invalidateAllModels() {
    }
}
