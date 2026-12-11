package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.RunWork;

public interface OwnedRunStepAction {
    void process(RunWork work);

    boolean continuesOwnedAiSection(RunWork previous, RunWork next);
}
