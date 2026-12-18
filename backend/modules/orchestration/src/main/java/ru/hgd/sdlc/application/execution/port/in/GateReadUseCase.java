package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.GateWithChatResult;
import ru.hgd.sdlc.application.execution.result.InputGatePermissionsResult;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface GateReadUseCase {
    List<GateWithChatResult> findGatesWithChatByRunId(UUID runId);

    Optional<GateInstanceEntity> findCurrentGate(UUID runId);

    List<GateInstanceEntity> findGateInbox(User user);

    InputGatePermissionsResult findInputGatePermissions(UUID gateId, User user);
}
