package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.CatalogModels;
import ru.hgd.sdlc.application.settings.RuntimeModelSelection;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.List;
import java.util.Optional;

public final class SharedWorkerModelCatalog implements CodingAgentModelCatalogPort {
    private final RuntimeModelSelection selections;
    private final WorkerModelCatalogStore store;

    public SharedWorkerModelCatalog(RuntimeModelSelection selections, WorkerModelCatalogStore store) {
        this.selections = selections;
        this.store = store;
    }

    @Override
    public List<AcpModelInfo> loadModels(String codingAgent) {
        return loadSharedSnapshot(codingAgent).orElseThrow().models();
    }

    @Override
    public void lockSettingsForConfirmation(CatalogModels prepared) {
        store.lockSettingsForConfirmation(prepared);
    }

    @Override
    public void lockSnapshotForConfirmation(CatalogModels prepared) {
        store.lockSnapshotForConfirmation(prepared);
    }

    @Override
    public Optional<CatalogModels> loadSharedSnapshot(String codingAgent) {
        String agent = TextUtil.normalize(codingAgent);
        return Optional.of(store.readOrRequest(selections.forAgent(agent))
                .orElseThrow(RunModelException::catalogUnavailable));
    }

    @Override
    public void invalidateMissingModel(String catalogKey, long catalogRevision, String modelId) {
        store.invalidateMissingModel(catalogKey, catalogRevision, modelId);
    }
}
