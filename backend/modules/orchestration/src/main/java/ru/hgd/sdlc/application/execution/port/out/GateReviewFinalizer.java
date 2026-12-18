package ru.hgd.sdlc.application.execution.port.out;

import java.util.UUID;

public interface GateReviewFinalizer {
    void tryFinalize(UUID cycleId);
}
