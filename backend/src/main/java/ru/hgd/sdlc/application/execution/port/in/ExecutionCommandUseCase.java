package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.port.in.ExecutionApproveUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionInputUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionReworkUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionStartUseCase;

public interface ExecutionCommandUseCase extends
        ExecutionStartUseCase,
        ExecutionCancelUseCase,
        ExecutionInputUseCase,
        ExecutionApproveUseCase,
        ExecutionReworkUseCase {
    void recoverActiveRuns();
}
