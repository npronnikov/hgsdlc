package ru.hgd.sdlc.application.execution.result;

import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;

import java.util.UUID;

public record InputGatePermissionsResult(UUID gateId, UUID runId, GateKind gateKind, GateStatus phase,
        long gateVersion, Permissions permissions) {
    public record Permissions(boolean canViewCode, boolean canSubmit, boolean canRework) {}
}
