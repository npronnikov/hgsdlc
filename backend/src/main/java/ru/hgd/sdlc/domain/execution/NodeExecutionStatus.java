package ru.hgd.sdlc.domain.execution;

public enum NodeExecutionStatus {
    CREATED,
    RUNNING,
    WAITING_GATE,
    SUCCEEDED,
    FAILED,
    CANCELLED
}
