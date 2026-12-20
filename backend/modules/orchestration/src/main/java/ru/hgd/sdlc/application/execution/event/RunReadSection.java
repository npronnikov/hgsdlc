package ru.hgd.sdlc.application.execution.event;

/** Durable invalidation of a Run resource, independent of the notification vocabulary. */
public enum RunReadSection {
    GATE("gate", RunChangeKind.GATE_CHANGED),
    AUDIT("audit", RunChangeKind.AUDIT_CHANGED),
    EXTERNAL_GATE("externalGate", RunChangeKind.GATE_CHANGED),
    // Delivery history uses the existing history signal, with its own durable section version.
    OUTBOUND_HOOKS("outboundHooks", RunChangeKind.AUDIT_CHANGED),
    PULL_REQUESTS("pullRequests", RunChangeKind.REPOSITORY_CHANGED);

    private final String key;
    private final RunChangeKind changeKind;

    RunReadSection(String key, RunChangeKind changeKind) {
        this.key = key;
        this.changeKind = changeKind;
    }

    public String key() {
        return key;
    }

    public RunChangeKind changeKind() {
        return changeKind;
    }
}
