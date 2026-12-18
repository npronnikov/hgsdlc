package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

public interface GateAssistantMutationAccess {
    void requireAssistantMutationAccess(UUID gateId, User actor);
}
