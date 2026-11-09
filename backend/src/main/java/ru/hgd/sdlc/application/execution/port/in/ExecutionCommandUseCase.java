package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.port.in.ExecutionApproveUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionInputUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionReworkUseCase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionStartUseCase;
import ru.hgd.sdlc.application.execution.command.CompleteTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.PurgeRunsBeforeCommand;
import ru.hgd.sdlc.application.execution.command.StartTakeoverCommand;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.execution.result.PurgeRunsBeforeResult;
import ru.hgd.sdlc.application.execution.result.SaveRunFileResult;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.UUID;

public interface ExecutionCommandUseCase extends
        ExecutionStartUseCase,
        ExecutionCancelUseCase,
        ExecutionInputUseCase,
        ExecutionApproveUseCase,
        ExecutionReworkUseCase,
        RunModelPreflightUseCase {
    /** Dispatch work from an already-decided result without adopting a later continuation epoch. */
    default void dispatchProcessRunStep(UUID runId, long capturedEpoch) {
        dispatchProcessRunStep(runId);
    }

    void recoverActiveRuns();

    GateActionResult startTakeover(UUID gateId, StartTakeoverCommand command, User user);

    GateActionResult completeTakeover(UUID gateId, CompleteTakeoverCommand command, User user);

    RunEntity recoverCrashedRun(UUID runId, User user);

    PurgeRunsBeforeResult purgeRunsBefore(PurgeRunsBeforeCommand command);

    SaveRunFileResult saveRunFile(UUID runId, String path, String content, String baseHash, User user);
}
