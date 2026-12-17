package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.RunWork;

public interface OwnedRunStepAction {
    enum Outcome {
        ADVANCED, PAUSED, UNCHANGED, CAPACITY_UNAVAILABLE, WORKSPACE_BUSY
    }

    Outcome process(RunWork work);

    boolean canContinue(RunWork next);
}
