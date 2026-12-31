package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.command.SubmitInputCommand;
import ru.hgd.sdlc.application.execution.result.AcceptedGateReply;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateKind;

import java.util.UUID;

public interface GateCommandUseCase {
    GateKind requireDecisionAccess(UUID gateId, User user);

    OperationGateway.Response<AcceptedGateReply> acceptInput(UUID gateId, SubmitInputCommand command, String key, User user);

    OperationGateway.Response<AcceptedGateReply> acceptInput(UUID gateId, SubmitInputCommand command,
            OperationGateway.Request<AcceptedGateReply> request, User user);

    OperationGateway.Response<AcceptedGateReply> acceptApproval(UUID gateId, ApproveGateCommand command, String key, User user);

    OperationGateway.Response<AcceptedGateReply> acceptExternalApproval(UUID gateId, ApproveGateCommand command,
            OperationGateway.Request<AcceptedGateReply> request, User user);

    OperationGateway.Response<AcceptedGateReply> acceptRework(UUID gateId, GateKind kind, ReworkGateCommand command,
            String key, User user);

    OperationGateway.Response<AcceptedGateReply> acceptExternalRework(UUID gateId, GateKind kind, ReworkGateCommand command,
            OperationGateway.Request<AcceptedGateReply> request, User user);
}
