package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.CatalogModels;

import java.util.List;
import java.util.Optional;

public interface CodingAgentModelCatalogPort {
    List<AcpModelInfo> loadModels(String codingAgent);

    default Optional<CatalogModels> loadSharedSnapshot(String codingAgent) {
        return Optional.empty();
    }

    default void lockSettingsForConfirmation(CatalogModels prepared) {
        throw RunModelException.confirmationStale();
    }

    default void lockSnapshotForConfirmation(CatalogModels prepared) {
        throw RunModelException.confirmationStale();
    }

    default Optional<List<AcpModelInfo>> refreshModelsIfDue(String codingAgent) {
        return Optional.empty();
    }

    default void invalidateMissingModel(String catalogKey, long catalogRevision, String modelId) {}

    default void invalidateModels(String codingAgent) {
    }

    default void invalidateAllModels() {
    }
}
