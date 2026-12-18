package ru.hgd.sdlc.application.execution.result;

import ru.hgd.sdlc.domain.execution.DebugContinuationEntity;
import ru.hgd.sdlc.domain.execution.DebugContinuationStatus;

import java.util.UUID;

public record DebugContinuationOperation(UUID operationId, UUID checkpointNodeExecutionId,
                                         DebugContinuationStatus status, String error) {
    public static DebugContinuationOperation from(DebugContinuationEntity operation) {
        return operation == null ? null : new DebugContinuationOperation(operation.getId(),
                operation.getCheckpointNodeExecutionId(), operation.getStatus(), operation.getFailureCode());
    }
}
