package ru.hgd.sdlc.application.settings;

import java.util.Optional;

public interface ExecutionSettingsSnapshotReader {
    Optional<ExecutionSettingsSnapshot> readAfter(long appliedRevision);

    final class UnreadableSnapshot extends RuntimeException {
        private final long revision;

        public UnreadableSnapshot(long revision, RuntimeException cause) {
            super("Execution settings snapshot could not be read", cause);
            this.revision = revision;
        }

        public long revision() {
            return revision;
        }
    }
}
