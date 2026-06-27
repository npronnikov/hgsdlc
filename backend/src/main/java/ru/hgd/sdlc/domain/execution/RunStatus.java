package ru.hgd.sdlc.domain.execution;

public enum RunStatus {
    CREATED,
    RUNNING,
    WAITING_GATE,
    HUMAN_TAKEOVER,
    WAITING_PUBLISH,
    PUBLISH_FAILED,
    CRASHED,
    COMPLETED,
    FAILED,
    CANCELLED
}
