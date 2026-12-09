package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.CatalogModels;
import ru.hgd.sdlc.application.settings.ExecutionModelProfiles;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.List;
import java.util.Optional;

public final class SharedWorkerModelCatalog implements CodingAgentModelCatalogPort {
    private final ExecutionModelProfiles profiles;
    private final WorkerModelCatalogStore store;

    public SharedWorkerModelCatalog(ExecutionModelProfiles profiles, WorkerModelCatalogStore store) {
        this.profiles = profiles;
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
        var profile = profiles.current().stream()
                .filter(selection -> selection.profile().codingAgent().equals(agent))
                .findFirst().orElseThrow(RunModelException::catalogUnavailable);
        return Optional.of(store.readOrRequest(profile).orElseThrow(RunModelException::catalogUnavailable));
    }
}
