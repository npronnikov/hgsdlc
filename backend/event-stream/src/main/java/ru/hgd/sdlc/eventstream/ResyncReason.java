package ru.hgd.sdlc.eventstream;

/** Stable reasons exposed by run.resync-required. */
public enum ResyncReason {
    LISTENER_RECONNECTED,
    QUEUE_OVERFLOW,
    PROJECTION_FAILED,
    SCOPE_CHANGED,
    SNAPSHOT_LIMIT,
    TRANSPORT_ERROR
}
