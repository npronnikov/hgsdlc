package ru.hgd.sdlc.application.execution.port.in;

import ru.hgd.sdlc.application.execution.result.WorkerRecoveryConfirmation;

import java.util.UUID;

public interface WorkerOperatorRecoveryUseCase {
    WorkerRecoveryConfirmation confirm(String workerId, UUID incarnationId, UUID predecessorId,
            String comment, UUID actorId, String actorName);
}
