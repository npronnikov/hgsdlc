package ru.hgd.sdlc.domain.execution;

/** Metadata required before attempting a workspace restore. Git verifies the actual objects. */
public final class RunCheckpoint {
    private RunCheckpoint() {}

    public static boolean available(boolean perAttempt, String sha, String ref) {
        return sha != null && !sha.isBlank() && (!perAttempt || (ref != null && !ref.isBlank()));
    }
}
