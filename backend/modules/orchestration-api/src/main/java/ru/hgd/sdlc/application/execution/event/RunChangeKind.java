package ru.hgd.sdlc.application.execution.event;

/** Observed changes in a committed Run transaction. */
public enum RunChangeKind {
    CREATED, RUN_CHANGED, GATE_CHANGED, ATTEMPT_CHANGED, REPOSITORY_CHANGED, AUDIT_CHANGED, REMOVED
}
