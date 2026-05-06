package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

public interface ExecutionApproveUseCase {
    GateActionResult approveGate(UUID gateId, ApproveGateCommand command, User user);

    void dispatchProcessRunStep(UUID runId);
}
