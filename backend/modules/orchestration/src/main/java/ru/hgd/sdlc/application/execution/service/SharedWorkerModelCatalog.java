package ru.hgd.sdlc.application.execution.service;

import org.springframework.beans.factory.ObjectProvider;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogRefresh;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.CatalogModels;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.CheckState;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.Selection;
import ru.hgd.sdlc.application.settings.RuntimeModelSelection;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

public final class SharedWorkerModelCatalog implements CodingAgentModelCatalogPort {
    private final RuntimeModelSelection selections;
    private final WorkerModelCatalogStore store;
    private final ObjectProvider<WorkerModelCatalogRefresh> refreshes;
    private final WorkerSettingQueries settings;

    public SharedWorkerModelCatalog(RuntimeModelSelection selections, WorkerModelCatalogStore store,
            ObjectProvider<WorkerModelCatalogRefresh> refreshes, WorkerSettingQueries settings) {
        this.selections = selections;
        this.store = store;
        this.refreshes = refreshes;
        this.settings = settings;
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
        var selection = selections.forAgent(TextUtil.normalize(codingAgent));
        var lookup = store.readOrRequest(selection);
        if (lookup.snapshot().isPresent()) {
            return lookup.snapshot();
        }
        var checkId = lookup.checkId().orElseThrow(RunModelException::catalogUnavailable);
        var heartbeat = WorkerScheduleTimers.heartbeatStaleAfter(settings::findById);
        long deadline = System.nanoTime() + WorkerModelCatalogRefresh.REQUEST_TIMEOUT.toNanos();
        var state = store.checkStatus(selection, checkId, heartbeat).state();
        boolean wait = switch (state) {
            case RUNNING -> true;
            case QUEUED -> {
                var refresh = refreshes.getIfAvailable();
                boolean dispatched = refresh != null && refresh.refresh(selection, checkId);
                yield dispatched || store.checkStatus(selection, checkId, heartbeat).state() == CheckState.RUNNING;
            }
            default -> false;
        };
        if (wait) {
            awaitRefresh(selection, checkId, heartbeat, deadline);
        }
        return Optional.of(store.read(selection).orElseThrow(RunModelException::catalogUnavailable));
    }

    private void awaitRefresh(Selection selection, UUID checkId, Duration heartbeat, long deadline) {
        try {
            while (System.nanoTime() < deadline) {
                var state = store.checkStatus(selection, checkId, heartbeat).state();
                switch (state) {
                    case SUCCEEDED, FAILED, SUPERSEDED, WAITING_FOR_WORKER, WAITING_FOR_SETTINGS -> { return; }
                    case QUEUED, RUNNING -> TimeUnit.MILLISECONDS.sleep(200);
                }
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void invalidateMissingModel(String catalogKey, long catalogRevision, String modelId) {
        store.invalidateMissingModel(catalogKey, catalogRevision, modelId);
    }
}
