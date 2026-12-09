package ru.hgd.sdlc.application.execution.port.out;

import java.util.UUID;

public interface RunOwnerLifecycle {
    void retry(UUID runId, long expectedRunVersion, String authorization);

    void recover(UUID runId, long expectedRunVersion, String authorization);
}
