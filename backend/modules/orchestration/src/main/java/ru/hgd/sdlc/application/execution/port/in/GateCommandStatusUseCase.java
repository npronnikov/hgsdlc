package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.GateCommandStatusResult;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

public interface GateCommandStatusUseCase {
    GateCommandStatusResult find(UUID gateId, UUID commandId, User user);
}
