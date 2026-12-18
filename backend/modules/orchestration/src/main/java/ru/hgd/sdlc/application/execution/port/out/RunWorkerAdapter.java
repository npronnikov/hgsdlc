package ru.hgd.sdlc.application.execution.port.out;

import java.util.UUID;

public interface RunWorkerAdapter {
    void wake(UUID runId);
}
