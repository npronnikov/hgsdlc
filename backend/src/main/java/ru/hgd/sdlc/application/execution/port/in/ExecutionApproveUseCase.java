package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.result.AcceptedGateReply;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.domain.auth.User;

import java.util.Optional;
import java.util.UUID;

public interface ExecutionApproveUseCase {
    GateActionResult approveGate(UUID gateId, ApproveGateCommand command, User user);

    /** Durable UUID-keyed command. Dispatch is owned by the executor after an actual transition; replay never dispatches. */
    GateActionResult approveGate(UUID gateId, ApproveGateCommand command, UUID key, User user);

    default Optional<OperationGateway.Response<AcceptedGateReply>> acceptOwnedApproval(UUID gateId,
            ApproveGateCommand command, String key, User user) {
        return Optional.empty();
    }

    void dispatchProcessRunStep(UUID runId);

    /** Dispatch a queued gate result without adopting a later continuation epoch. */
    default void dispatchProcessRunStep(UUID runId, long capturedEpoch) {
        dispatchProcessRunStep(runId);
    }
}
