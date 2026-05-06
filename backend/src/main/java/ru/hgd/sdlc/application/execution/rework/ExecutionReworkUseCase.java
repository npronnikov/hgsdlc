package ru.hgd.sdlc.application.execution.rework;

import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.dto.GateActionResult;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

public interface ExecutionReworkUseCase {
    GateActionResult requestRework(UUID gateId, ReworkGateCommand command, User user);

    void dispatchProcessRunStep(UUID runId);
}
