package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.DispatchableRun;

public interface OwnedRunDispatchStages {
    void advance(DispatchableRun next);

    boolean continuesOwnedAiSection(RunWork previous, RunWork next);
}
