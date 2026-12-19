package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.port.in.CodingAgentCheckQueries;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.CheckState;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.CheckStatus;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.RefreshReason;
import ru.hgd.sdlc.application.settings.RuntimeModelSelection;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;

import java.time.Duration;
import java.util.UUID;

public final class CodingAgentCheckService implements CodingAgentCheckQueries {
    private final RuntimeModelSelection selections;
    private final WorkerModelCatalogStore store;
    private final WorkerSettingQueries settings;

    public CodingAgentCheckService(RuntimeModelSelection selections, WorkerModelCatalogStore store, WorkerSettingQueries settings) {
        this.selections = selections;
        this.store = store;
        this.settings = settings;
    }

    public CheckStatus start() {
        return store.requestCheck(selections.current(), RefreshReason.MANUAL, heartbeatTimeout())
                .orElseThrow(RunModelException::catalogUnavailable);
    }

    public CheckStatus status(UUID checkId) {
        return store.checkStatus(selections.current(), checkId, heartbeatTimeout());
    }

    @Override
    public boolean isSuccessful(UUID checkId) {
        return status(checkId).state() == CheckState.SUCCEEDED;
    }

    private Duration heartbeatTimeout() {
        return WorkerScheduleTimers.heartbeatStaleAfter(settings::findById);
    }
}
