package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.port.in.ExecutionApproveUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionInputUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionReworkUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionStartUseCase;
import ru.hgd.sdlc.application.execution.command.PurgeRunsBeforeCommand;
import ru.hgd.sdlc.application.execution.result.PurgeRunsBeforeResult;

public interface ExecutionCommandUseCase extends
        ExecutionStartUseCase,
        ExecutionCancelUseCase,
        ExecutionInputUseCase,
        ExecutionApproveUseCase,
        ExecutionReworkUseCase {
    void recoverActiveRuns();

    PurgeRunsBeforeResult purgeRunsBefore(PurgeRunsBeforeCommand command);
}
