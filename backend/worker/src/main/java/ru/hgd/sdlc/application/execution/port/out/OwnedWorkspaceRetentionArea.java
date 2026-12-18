package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.domain.execution.WorkspaceCleanupReason;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;

public interface OwnedWorkspaceRetentionArea {
    Path root();

    boolean mounted();

    /** Checks native ownership without stopping live work; call with the Run's cleanup permit held. */
    boolean noNativeWriters(UUID runId) throws IOException;

    Optional<RunDirectory> openRun(UUID runId) throws IOException;

    record Deletion(long freedNow, long totalBytes, WorkspaceCleanupReason reason, boolean complete) {}

    interface RunDirectory extends AutoCloseable {
        boolean hasContentsToDelete();

        /** Deletes direct children other than .hgsdlc from the opened Run directory. */
        Deletion deleteContents(BooleanSupplier permit, WorkspaceCleanupReason reason) throws IOException;

        Deletion deleteSessions(BooleanSupplier permit) throws IOException;

        /** Recheck admission before dropping session metadata after the cleanup log is durable. */
        void finishCleanup(BooleanSupplier permit) throws IOException;

        @Override
        void close() throws IOException;
    }
}
