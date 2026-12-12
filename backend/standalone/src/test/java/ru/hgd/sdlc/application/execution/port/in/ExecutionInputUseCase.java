package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.command.SubmitInputCommand;
import ru.hgd.sdlc.application.execution.result.AcceptedGateReply;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.domain.auth.User;

import java.util.Optional;
import java.util.UUID;

public interface ExecutionInputUseCase {
    GateActionResult submitInput(UUID gateId, SubmitInputCommand command, User user);

    default Optional<OperationGateway.Response<AcceptedGateReply>> acceptOwnedInput(UUID gateId,
            SubmitInputCommand command, String key, User user) {
        return Optional.empty();
    }

    void dispatchProcessRunStep(UUID runId);
}
