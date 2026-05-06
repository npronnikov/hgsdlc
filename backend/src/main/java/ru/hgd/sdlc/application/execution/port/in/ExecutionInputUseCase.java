package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.command.SubmitInputCommand;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

public interface ExecutionInputUseCase {
    GateActionResult submitInput(UUID gateId, SubmitInputCommand command, User user);

    void dispatchProcessRunStep(UUID runId);
}
