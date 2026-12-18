package ru.hgd.sdlc.adapters.plugin.shared;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.adapters.plugin.agent.acp.OpenCodeSessionCleanup;
import ru.hgd.sdlc.application.execution.port.out.OwnedWorkspaceRetentionArea;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceRoot;
import ru.hgd.sdlc.domain.execution.WorkspaceCleanupReason;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static ru.hgd.sdlc.adapters.plugin.shared.WorkspaceCleanupFilesystem.attributes;
import static ru.hgd.sdlc.adapters.plugin.shared.WorkspaceCleanupFilesystem.checkEntry;
import static ru.hgd.sdlc.adapters.plugin.shared.WorkspaceCleanupFilesystem.inspect;
import static ru.hgd.sdlc.adapters.plugin.shared.WorkspaceCleanupFilesystem.openDirectory;
import static ru.hgd.sdlc.adapters.plugin.shared.WorkspaceCleanupFilesystem.requireVolume;

public final class OwnedRunWorkspaceRetentionArea implements OwnedWorkspaceRetentionArea {
    private static final Logger log = LoggerFactory.getLogger(OwnedRunWorkspaceRetentionArea.class);
    private final Path root;
    private final WorkerWorkspaceLease lease;
    private final WorkerRunProcesses processes;
    private final OpenCodeSessionCleanup sessions;

    public OwnedRunWorkspaceRetentionArea(Path root, WorkerWorkspaceLease lease, WorkerRunProcesses processes,
            OpenCodeSessionCleanup sessions) {
        this.root = root;
        this.lease = lease;
        this.processes = processes;
        this.sessions = sessions;
    }

    @Override
    public Path root() {
        return root;
    }

    @Override
    public boolean mounted() {
        return lease.verifyMountedVolume();
    }

    @Override
    public boolean noNativeWriters(UUID runId) throws IOException {
        return processes.noRetentionWriters(runId, RunWorkspaceRoot.resolve(root, runId));
    }

    @Override
    public Optional<RunDirectory> openRun(UUID runId) throws IOException {
        requireVolume(lease);
        var opened = Files.newDirectoryStream(root);
        try {
            if (!(opened instanceof SecureDirectoryStream<Path> volume)
                    || !lease.matchesMountedDirectory(attributes(volume))) {
                throw new IOException("Worker PVC could not be opened safely");
            }
            var store = Files.getFileStore(root);
            Path path = RunWorkspaceRoot.resolve(root, runId);
            Path runsPath = path.getParent();
            Path runsName = runsPath.getFileName();
            var expectedRuns = inspect(volume, runsName, runsPath, store);
            if (expectedRuns != null) {
                var runs = openDirectory(volume, runsName, expectedRuns);
                try {
                    Path name = path.getFileName();
                    var expectedRun = inspect(runs, name, path, store);
                    if (expectedRun != null) {
                        var run = openDirectory(runs, name, expectedRun);
                        try {
                            return Optional.of(new OpenRun(runId, volume, runs, run, path, store, expectedRuns, expectedRun));
                        } catch (IOException | RuntimeException | Error failure) {
                            closeAfterFailure(run, failure);
                            throw failure;
                        }
                    }
                } catch (IOException | RuntimeException | Error failure) {
                    closeAfterFailure(runs, failure);
                    throw failure;
                }
                runs.close();
            }
        } catch (IOException | RuntimeException | Error failure) {
            closeAfterFailure(opened, failure);
            throw failure;
        }
        opened.close();
        return Optional.empty();
    }

    private static void closeAfterFailure(DirectoryStream<Path> directory, Throwable failure) {
        try {
            directory.close();
        } catch (IOException closeFailure) {
            failure.addSuppressed(closeFailure);
        }
    }

    private final class OpenRun implements RunDirectory {
        private final UUID runId;
        private OpenCodeRunMarker marker;
        private final SecureDirectoryStream<Path> volume;
        private final SecureDirectoryStream<Path> runs;
        private final SecureDirectoryStream<Path> run;
        private final Path path;
        private final FileStore store;
        private final BasicFileAttributes expectedRuns;
        private final BasicFileAttributes expectedRun;
        private final List<Path> children = new ArrayList<>();

        private OpenRun(UUID runId, SecureDirectoryStream<Path> volume, SecureDirectoryStream<Path> runs,
                SecureDirectoryStream<Path> run, Path path, FileStore store,
                BasicFileAttributes expectedRuns, BasicFileAttributes expectedRun) throws IOException {
            this.runId = runId;
            this.volume = volume;
            this.runs = runs;
            this.run = run;
            this.path = path;
            this.store = store;
            this.expectedRuns = expectedRuns;
            this.expectedRun = expectedRun;
            for (Path child : run) {
                Path name = child.getFileName();
                if (OpenCodeRunMarker.matches(name)) {
                    if (marker != null) throw new IOException("Multiple OpenCode markers");
                    marker = OpenCodeRunMarker.read(name, inspect(run, name, path.resolve(name), store));
                } else if (!".hgsdlc".equals(name.toString())) {
                    children.add(name);
                }
            }
        }

        @Override
        public boolean hasContentsToDelete() {
            return marker != null || !children.isEmpty();
        }

        @Override
        public Deletion deleteContents(BooleanSupplier permit, WorkspaceCleanupReason reason, boolean prelaunch)
                throws IOException {
            verifyRunDirectory();
            long bytes = 0;
            for (Path name : children) {
                if (!permit.getAsBoolean()) {
                    throw new IOException("Worker lost retention admission");
                }
                verifyRunDirectory();
                bytes += delete(run, name, path.resolve(name), store);
            }
            if (marker == null) return new Deletion(bytes, bytes, reason, true);
            verifyRunDirectory();
            if (!permit.getAsBoolean()) throw new IOException("Worker lost retention admission");
            marker = marker.account(run, reason, bytes);
            boolean complete = false;
            if (!prelaunch) {
                try {
                    sessions.clean(path, marker.digest(), () -> admitted(permit));
                    complete = true;
                } catch (IOException failure) {
                    log.warn("OpenCode cleanup deferred run_id={}", runId, failure);
                }
            }
            return new Deletion(bytes, marker.bytes(), marker.reason(), complete);
        }

        private boolean admitted(BooleanSupplier permit) {
            try {
                if (!permit.getAsBoolean() || !noNativeWriters(runId)) return false;
                verifyRunDirectory();
                checkEntry(run, marker.name(), marker.entry());
                return true;
            } catch (IOException unavailable) {
                return false;
            }
        }

        @Override
        public void finishCleanup(BooleanSupplier permit) throws IOException {
            if (marker != null) {
                if (!admitted(permit)) throw new IOException("Worker lost retention admission");
                marker.remove(run);
            }
        }

        private void verifyRunDirectory() throws IOException {
            checkEntry(volume, path.getParent().getFileName(), expectedRuns);
            checkEntry(runs, path.getFileName(), expectedRun);
        }

        @Override
        public void close() throws IOException {
            try (volume; runs; run) {
                // Keep the entire chain open while deleting through the Run directory handle.
            }
        }
    }

    private static long delete(SecureDirectoryStream<Path> parent, Path name, Path path, FileStore store) throws IOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Workspace retention was interrupted");
        }
        var entry = inspect(parent, name, path, store);
        if (entry == null) {
            return 0;
        }
        if (entry.isRegularFile() || entry.isSymbolicLink()) {
            checkEntry(parent, name, entry);
            parent.deleteFile(name);
            return entry.isRegularFile() ? entry.size() : 0;
        }
        long bytes = 0;
        try (var nested = openDirectory(parent, name, entry)) {
            for (var child : nested) {
                Path childName = child.getFileName();
                bytes += delete(nested, childName, path.resolve(childName), store);
            }
        }
        checkEntry(parent, name, entry);
        parent.deleteDirectory(name);
        return bytes;
    }
}
