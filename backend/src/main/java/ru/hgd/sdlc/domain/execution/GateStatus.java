package ru.hgd.sdlc.domain.execution;

public enum GateStatus {
    AWAITING_INPUT,
    SUBMITTED,
    AWAITING_DECISION,
    APPROVED,
    REWORK_REQUESTED,
    FAILED_VALIDATION,
    CANCELLED
}
