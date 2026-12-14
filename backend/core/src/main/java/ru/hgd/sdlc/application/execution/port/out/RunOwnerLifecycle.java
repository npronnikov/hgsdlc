package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

public interface RunOwnerLifecycle {
    void retry(UUID runId, long expectedRunVersion, User user, String authorization);

    void recover(UUID runId, long expectedRunVersion, User user, String authorization);

    void resume(UUID runId, long expectedRunVersion, User user, String authorization);

    void retryPublish(UUID runId, long expectedRunVersion, User user, String authorization);
}
