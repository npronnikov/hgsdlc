package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.result.AcceptedGateReply;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.domain.auth.User;

import java.util.Optional;
import java.util.UUID;

public interface ExecutionReworkUseCase {
    GateActionResult requestRework(UUID gateId, ReworkGateCommand command, User user);

    /** Durable UUID-keyed command. Dispatch is owned by the executor after an actual transition; replay never dispatches. */
    GateActionResult requestRework(UUID gateId, ReworkGateCommand command, UUID key, User user);

    default Optional<OperationGateway.Response<AcceptedGateReply>> acceptOwnedRework(UUID gateId,
            ReworkGateCommand command, String key, User user) {
        return Optional.empty();
    }

    void dispatchProcessRunStep(UUID runId);
}
