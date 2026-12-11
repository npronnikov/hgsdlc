package ru.hgd.sdlc.application.execution.result;

/** Result of a POST command, distinct from a persisted snapshot operation. */
public record CaptureFailureSnapshotOutcome(Kind kind, FailureSnapshotResult snapshot) {
    public enum Kind { PROCESSED, ALREADY_PUSHED, NOTHING_TO_SAVE }

    public static CaptureFailureSnapshotOutcome processed(FailureSnapshotResult snapshot) {
        return new CaptureFailureSnapshotOutcome(Kind.PROCESSED, snapshot);
    }

    public static CaptureFailureSnapshotOutcome alreadyPushed(FailureSnapshotResult snapshot) {
        return new CaptureFailureSnapshotOutcome(Kind.ALREADY_PUSHED, snapshot);
    }

    public static CaptureFailureSnapshotOutcome nothingToSave() {
        return new CaptureFailureSnapshotOutcome(Kind.NOTHING_TO_SAVE, null);
    }
}
