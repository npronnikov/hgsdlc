package ru.hgd.sdlc.adapters.plugin.shared;

import ru.hgd.sdlc.application.execution.port.out.OwnedWorkspaceRetentionArea;

import java.io.IOException;
import java.io.InterruptedIOException;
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
    private final Path root;
    private final WorkerWorkspaceLease lease;
    private final WorkerRunProcesses processes;

    public OwnedRunWorkspaceRetentionArea(Path root, WorkerWorkspaceLease lease, WorkerRunProcesses processes) {
        this.root = root;
        this.lease = lease;
        this.processes = processes;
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
        return processes.noRetentionWriters(runId, root.resolve(runId.toString()));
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
            Path name = Path.of(runId.toString());
            Path path = root.resolve(name);
            var expected = inspect(volume, name, path, store);
            if (expected == null) {
                opened.close();
                return Optional.empty();
            }
            var run = openDirectory(volume, name, expected);
            try {
                return Optional.of(new OpenRun(volume, run, path, store, expected));
            } catch (RuntimeException | Error failure) {
                try {
                    run.close();
                } catch (IOException closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
                throw failure;
            }
        } catch (IOException | RuntimeException | Error failure) {
            try {
                opened.close();
            } catch (IOException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    private static final class OpenRun implements RunDirectory {
        private final SecureDirectoryStream<Path> volume;
        private final SecureDirectoryStream<Path> run;
        private final Path path;
        private final FileStore store;
        private final BasicFileAttributes expected;
        private final List<Path> children = new ArrayList<>();

        private OpenRun(SecureDirectoryStream<Path> volume, SecureDirectoryStream<Path> run, Path path,
                FileStore store, BasicFileAttributes expected) {
            this.volume = volume;
            this.run = run;
            this.path = path;
            this.store = store;
            this.expected = expected;
            for (Path child : run) {
                Path name = child.getFileName();
                if (!".hgsdlc".equals(name.toString())) {
                    children.add(name);
                }
            }
        }

        @Override
        public boolean hasContentsToDelete() {
            return !children.isEmpty();
        }

        @Override
        public long deleteContents(BooleanSupplier permit) throws IOException {
            checkEntry(volume, path.getFileName(), expected);
            long bytes = 0;
            for (Path name : children) {
                if (!permit.getAsBoolean()) {
                    throw new IOException("Worker lost retention admission");
                }
                checkEntry(volume, path.getFileName(), expected);
                bytes += delete(run, name, path.resolve(name), store);
            }
            return bytes;
        }

        @Override
        public void close() throws IOException {
            try (volume; run) {
                // Both directory handles stay open for the entire protected cleanup.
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
