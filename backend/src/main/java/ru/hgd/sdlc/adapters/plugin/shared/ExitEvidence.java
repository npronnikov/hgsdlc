package ru.hgd.sdlc.adapters.plugin.shared;

/** Evidence for the OS process group. Java writers have a separate completion barrier. */
public record ExitEvidence(Kind kind, String diagnostic) {
    public enum Kind { NEVER_STARTED, TREE_REAPED, CONTAINER_TERMINATED, UNCONFIRMED }

    public ExitEvidence(boolean groupExited, String diagnostic) {
        this(groupExited ? Kind.TREE_REAPED : Kind.UNCONFIRMED, diagnostic);
    }

    public boolean groupExited() {
        return switch (kind) {
            case NEVER_STARTED, TREE_REAPED, CONTAINER_TERMINATED -> true;
            case UNCONFIRMED -> false;
        };
    }

    public static ExitEvidence neverStarted() {
        return new ExitEvidence(Kind.NEVER_STARTED, "");
    }

    public static ExitEvidence treeReaped() {
        return new ExitEvidence(Kind.TREE_REAPED, "");
    }
}
