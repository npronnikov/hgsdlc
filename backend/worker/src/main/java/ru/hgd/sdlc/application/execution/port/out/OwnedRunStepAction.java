package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.RunWork;

public interface OwnedRunStepAction {
    enum Outcome {
        ADVANCED, PAUSED, UNCHANGED, CAPACITY_UNAVAILABLE
    }

    Outcome process(RunWork work);

    boolean canContinue(RunWork next);
}
