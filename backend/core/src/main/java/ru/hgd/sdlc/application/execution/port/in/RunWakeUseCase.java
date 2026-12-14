package ru.hgd.sdlc.application.execution.port.in;

import java.util.UUID;

public interface RunWakeUseCase {
    void wakeAfterCommit(UUID runId);
}
