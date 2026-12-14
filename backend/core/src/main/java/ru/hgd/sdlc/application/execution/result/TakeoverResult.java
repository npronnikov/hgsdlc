package ru.hgd.sdlc.application.execution.result;

import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.UUID;

public record TakeoverResult(UUID gateId, GateStatus status, long resourceVersion, RunStatus runStatus) {
    public static TakeoverResult from(GateActionResult result) {
        var gate = result.gate();
        return new TakeoverResult(gate.getId(), gate.getStatus(), gate.getResourceVersion(), result.run().getStatus());
    }
}
