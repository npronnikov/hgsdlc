package ru.hgd.sdlc.application.settings;

import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore.Selection;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;

public final class RuntimeModelSelection {
    private final AgentWorkspaceSettings agents;
    private final WorkerExecutionSettings settings;
    private final String executionProfileKey;

    public RuntimeModelSelection(AgentWorkspaceSettings agents, SettingsRepository settings, String executionProfileKey) {
        this.agents = agents;
        this.settings = new WorkerExecutionSettings(settings::findById);
        this.executionProfileKey = executionProfileKey;
    }

    public Selection current() {
        // Read the revision first so the store can detect a concurrent change of the selected agent.
        long revision = revision();
        return new Selection(agents.getRuntimeCodingAgent(), executionProfileKey, revision);
    }

    public Selection forAgent(String agent) {
        return new Selection(agent, executionProfileKey, revision());
    }

    private long revision() {
        return settings.revision().orElseThrow(RunModelException::catalogUnavailable);
    }
}
