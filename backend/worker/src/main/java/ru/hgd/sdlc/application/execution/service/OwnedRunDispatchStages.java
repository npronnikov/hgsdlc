package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.OwnedExternalGateAction;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunStepAction;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.DispatchableRun;

public class OwnedRunDispatchStages {
    private final OwnedRunWorkspacePreparation workspace;
    private final OwnedRunStepAction steps;
    private final RunPublishService publish;
    private final OwnedExternalGateAction gates;

    public OwnedRunDispatchStages(OwnedRunWorkspacePreparation workspace, OwnedRunStepAction steps,
            RunPublishService publish, OwnedExternalGateAction gates) {
        this.workspace = workspace;
        this.steps = steps;
        this.publish = publish;
        this.gates = gates;
    }

    public void advance(DispatchableRun next) {
        switch (next.stage()) {
            case CREATED -> workspace.prepare(next.fence());
            case QUEUED -> steps.process(next.fence());
            case WAITING_PUBLISH -> publish.publishOwned(next.fence());
            case WAITING_EXTERNAL_GATE -> gates.process(next.fence());
            case STOPPING -> throw new IllegalStateException("Stop must use the control executor");
        }
    }

    public boolean continuesOwnedAiSection(RunWork previous, RunWork next) {
        return steps.continuesOwnedAiSection(previous, next);
    }
}
