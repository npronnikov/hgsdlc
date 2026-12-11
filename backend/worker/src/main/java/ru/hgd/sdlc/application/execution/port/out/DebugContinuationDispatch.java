package ru.hgd.sdlc.application.execution.port.out;

import java.util.UUID;

public interface DebugContinuationDispatch {
    boolean tryDispatchContinuationStep(UUID runId, long capturedEpoch);
}
