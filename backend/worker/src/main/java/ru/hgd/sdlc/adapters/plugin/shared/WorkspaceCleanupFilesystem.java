package ru.hgd.sdlc.adapters.plugin.shared;

import ru.hgd.sdlc.adapters.plugin.agent.acp.OpenCodeSessionCleanup;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.HashSet;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Unlinks children through verified directory handles. Never follows links. */
final class WorkspaceCleanupFilesystem {
    private final OpenCodeSessionCleanup sessions;

    WorkspaceCleanupFilesystem(OpenCodeSessionCleanup sessions) {
        this.sessions = sessions;
    }

    void delete(WorkerWorkspaceLease lease, Path volume, Path target, boolean removeEmptyParent,
            BooleanSupplier runAdmitted) throws IOException {
        requireVolume(lease);
        if (!volume.isAbsolute() || !target.isAbsolute() || !target.equals(target.normalize())
                || target.equals(volume) || !target.startsWith(volume)) {
            throw new IOException("Cleanup path is outside the verified volume");
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(volume)) {
            if (!(stream instanceof SecureDirectoryStream<Path> root)) {
                throw new IOException("The workspace filesystem does not support secure directory operations");
            }
            if (!lease.matchesMountedDirectory(attributes(root))) {
                throw new IOException("Workspace volume changed while opening it");
            }
            requireVolume(lease);
            deleteTarget(root, volume, volume.relativize(target), Files.getFileStore(volume), removeEmptyParent, runAdmitted);
        }
        requireVolume(lease);
    }

    private void deleteTarget(SecureDirectoryStream<Path> parent, Path absoluteParent, Path remaining, FileStore store,
            boolean removeEmptyParent, BooleanSupplier runAdmitted) throws IOException {
        Path name = remaining.getName(0);
        Path path = absoluteParent.resolve(name);
        BasicFileAttributes entry = inspect(parent, name, path, store);
        if (entry == null) {
            return;
        }
        var bound = runAdmitted == null ? null : boundTo(runAdmitted, parent, name, entry);
        try (var child = openDirectory(parent, name, entry)) {
            if (remaining.getNameCount() == 1) {
                var marker = deleteContents(child, path, store, runAdmitted != null);
                if (marker != null) {
                    var admitted = boundTo(bound, child, marker.name(), marker.entry());
                    sessions.clean(path, marker.digest(), admitted);
                    if (!admitted.getAsBoolean()) throw new IOException("Worker lost cleanup admission");
                    marker.remove(child);
                    if (!bound.getAsBoolean()) throw new IOException("Worker lost cleanup admission");
                }
            } else {
                deleteTarget(child, path, remaining.subpath(1, remaining.getNameCount()), store, removeEmptyParent, bound);
                if (bound != null) checkEntry(parent, name, entry);
            }
        }
        if (remaining.getNameCount() == 1) {
            checkEntry(parent, name, entry);
            parent.deleteDirectory(name);
        } else if (removeEmptyParent && remaining.getNameCount() == 2) {
            try {
                checkEntry(parent, name, entry);
                parent.deleteDirectory(name);
            } catch (DirectoryNotEmptyException | NoSuchFileException expected) {
                // A sibling may still be present, or another owner may have removed the empty parent.
            }
        }
    }

    // An open directory handle remains usable even after its name has been replaced.
    private static BooleanSupplier boundTo(BooleanSupplier admitted, SecureDirectoryStream<Path> parent,
            Path name, BasicFileAttributes entry) {
        return () -> {
            if (!admitted.getAsBoolean()) return false;
            try {
                checkEntry(parent, name, entry);
                return true;
            } catch (IOException unavailable) {
                return false;
            }
        };
    }

    private OpenCodeRunMarker deleteContents(SecureDirectoryStream<Path> directory, Path path, FileStore store,
            boolean runRoot) throws IOException {
        OpenCodeRunMarker marker = null;
        var permissions = directory.getFileAttributeView(PosixFileAttributeView.class);
        if (permissions != null) {
            var mode = new HashSet<>(permissions.readAttributes().permissions());
            if (mode.add(PosixFilePermission.OWNER_WRITE)) {
                permissions.setPermissions(mode);
            }
        }
        for (Path child : directory) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedIOException("Workspace cleanup was interrupted");
            }
            Path name = child.getFileName();
            Path target = path.resolve(name);
            var entry = inspect(directory, name, target, store);
            if (runRoot && OpenCodeRunMarker.matches(name)) {
                if (marker != null) throw new IOException("Multiple OpenCode markers");
                marker = OpenCodeRunMarker.read(name, entry);
                continue;
            }
            if (entry == null) {
                continue;
            }
            if (entry.isDirectory()) {
                try (var nested = openDirectory(directory, name, entry)) {
                    deleteContents(nested, target, store, false);
                }
                checkEntry(directory, name, entry);
                directory.deleteDirectory(name);
            } else if (entry.isRegularFile() || entry.isSymbolicLink()) {
                checkEntry(directory, name, entry);
                directory.deleteFile(name);
            } else {
                throw new IOException("Unexpected file type in cleanup target");
            }
        }
        return marker;
    }

    static BasicFileAttributes inspect(SecureDirectoryStream<Path> parent, Path name, Path absolute, FileStore store)
            throws IOException {
        try {
            var entry = parent.getFileAttributeView(name, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS)
                    .readAttributes();
            if (!entry.isSymbolicLink() && !store.equals(Files.getFileStore(absolute))) {
                throw new IOException("Cleanup target crosses filesystems");
            }
            return entry;
        } catch (NoSuchFileException gone) {
            return null;
        }
    }

    static SecureDirectoryStream<Path> openDirectory(SecureDirectoryStream<Path> parent, Path name,
            BasicFileAttributes expected) throws IOException {
        if (!expected.isDirectory()) {
            throw new IOException("Cleanup target is not a directory");
        }
        var child = parent.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS);
        try {
            if (!sameEntry(expected, attributes(child))) {
                throw new IOException("Cleanup target changed while opening it");
            }
            return child;
        } catch (IOException | RuntimeException failure) {
            child.close();
            throw failure;
        }
    }

    static void requireVolume(WorkerWorkspaceLease lease) throws IOException {
        if (!lease.verifyMountedVolume()) {
            throw new IOException("Worker workspace mount no longer matches the held lease");
        }
    }

    static void checkEntry(SecureDirectoryStream<Path> parent, Path name, BasicFileAttributes expected)
            throws IOException {
        var current = parent.getFileAttributeView(name, BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS)
                .readAttributes();
        if (!sameEntry(expected, current)) {
            throw new IOException("Cleanup target changed before removal");
        }
    }

    static BasicFileAttributes attributes(SecureDirectoryStream<Path> directory) throws IOException {
        return directory.getFileAttributeView(BasicFileAttributeView.class).readAttributes();
    }

    private static boolean sameEntry(BasicFileAttributes expected, BasicFileAttributes current) {
        return expected.fileKey() != null && Objects.equals(expected.fileKey(), current.fileKey());
    }
}
