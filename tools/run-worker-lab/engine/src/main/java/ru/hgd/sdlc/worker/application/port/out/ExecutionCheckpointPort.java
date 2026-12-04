package ru.hgd.sdlc.worker.application.port.out;

import java.util.UUID;

public interface ExecutionCheckpointPort {
    enum Point {
        BEFORE_WAKE_DELIVERY, AFTER_FIRST_CHECKOUT, BEFORE_WORKSPACE_COMMIT, AFTER_WORKSPACE_COMMIT,
        AFTER_SESSION, AFTER_BEGIN_COMMIT, BETWEEN_AI_NODES, AFTER_AGENT_WRITE, BEFORE_PROCESS_EXIT,
        BEFORE_GATE_APPLY, AFTER_GATE_WRITE, AFTER_GIT_PUSH, BEFORE_HEARTBEAT
    }

    void hit(Point point, UUID runId) throws InterruptedException;
}
