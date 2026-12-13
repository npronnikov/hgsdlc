package ru.hgd.sdlc.application.execution.result;

import java.time.Instant;
import java.util.UUID;

public record WorkerRecoveryConfirmation(
        UUID predecessorIncarnationId,
        UUID volumeId,
        String comment,
        String actorName,
        Instant confirmedAt
) {}
