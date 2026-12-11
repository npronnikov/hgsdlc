package ru.hgd.sdlc.domain.execution;

public enum NodeExecutionStatus {
    CREATED,
    RUNNING,
    WAITING_GATE,
    WAITING_EXTERNAL_GATE,
    CRASHED,
    SUCCEEDED,
    FAILED,
    CANCELLED
}
