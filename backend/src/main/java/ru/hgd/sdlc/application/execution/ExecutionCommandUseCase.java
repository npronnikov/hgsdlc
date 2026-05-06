package ru.hgd.sdlc.application.execution;

import ru.hgd.sdlc.application.execution.approve.ExecutionApproveUseCase;
import ru.hgd.sdlc.application.execution.cancel.ExecutionCancelUseCase;
import ru.hgd.sdlc.application.execution.input.ExecutionInputUseCase;
import ru.hgd.sdlc.application.execution.rework.ExecutionReworkUseCase;
import ru.hgd.sdlc.application.execution.start.ExecutionStartUseCase;

public interface ExecutionCommandUseCase extends
        ExecutionStartUseCase,
        ExecutionCancelUseCase,
        ExecutionInputUseCase,
        ExecutionApproveUseCase,
        ExecutionReworkUseCase {
    void recoverActiveRuns();
}
