package ru.hgd.sdlc.application.execution.port.out;

import java.util.UUID;

public interface RunOwnerRetry {
    void retry(UUID runId, long expectedRunVersion, String authorization);
}
