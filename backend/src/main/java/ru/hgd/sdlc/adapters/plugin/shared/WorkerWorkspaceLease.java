package ru.hgd.sdlc.adapters.plugin.shared;

import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static java.nio.charset.StandardCharsets.UTF_8;

public final class WorkerWorkspaceLease implements AutoCloseable {
    private static final String VOLUME_ID_FILE = ".hgsdlc-volume-id";
    private static final Set<Path> LOCALLY_HELD = ConcurrentHashMap.newKeySet();

    private final Path volume;
    private final UUID volumeId;
    private final Object volumeKey;
    private final Object lockKey;
    private final Path lockPath;
    private final FileChannel channel;
    private final FileLock lock;
    private UUID workspaceBindingId;

    private WorkerWorkspaceLease(Path volume, UUID volumeId, Object volumeKey, Object lockKey, Path lockPath,
            FileChannel channel, FileLock lock) {
        this.volume = volume;
        this.volumeId = volumeId;
        this.volumeKey = volumeKey;
        this.lockKey = lockKey;
        this.lockPath = lockPath;
        this.channel = channel;
        this.lock = lock;
    }

    public static UUID standaloneVolumeId(Path mount, boolean initialize) throws IOException {
        if (initialize) {
            Files.createDirectories(mount, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        }
        Path marker = mount.resolve(VOLUME_ID_FILE);
        if (initialize && Files.notExists(marker, LinkOption.NOFOLLOW_LINKS)) {
            publishVolumeId(marker);
        }
        try {
            UUID volumeId = readIdentity(marker, "Invalid standalone workspace volume ID");
            if (initialize) {
                try (var parent = FileChannel.open(mount, StandardOpenOption.READ)) {
                    parent.force(true);
                }
            }
            return volumeId;
        } catch (NoSuchFileException missing) {
            throw new IOException("Standalone worker requires its original workspace and .hgsdlc-volume-id", missing);
        }
    }

    /** The caller keeps this handle until process and Java writer shutdown completes. */
    public static WorkerWorkspaceLease acquire(Path mount, UUID expectedVolumeId, String workerId) throws IOException {
        Objects.requireNonNull(expectedVolumeId, "expected workspace volume ID");
        if (workerId == null || workerId.isBlank()) {
            throw new IllegalArgumentException("Worker ID is required for a workspace lease");
        }

        Path volume = mount.toRealPath();
        verifyVolume(volume, expectedVolumeId);
        Object volumeKey = identityOf(volume);
        Path metadata = directory(volume.resolve(".hgsdlc-workers"));
        Path worker = directory(metadata.resolve(ChecksumUtil.sha256(workerId)));
        Path lockPath = worker.resolve("runtime.lock");
        // On some filesystems, closing another descriptor for this inode can release JVM-held locks.
        if (!LOCALLY_HELD.add(lockPath)) {
            throw new IOException("Worker workspace already has a lease in this JVM");
        }

        FileChannel channel = null;
        try {
            channel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS);
            FileLock lock = channel.tryLock();
            if (lock == null) {
                throw new IOException("Worker workspace is leased by another JVM");
            }
            verifyVolume(volume, expectedVolumeId);
            if (!Objects.equals(volumeKey, identityOf(volume))) {
                throw new IOException("Worker workspace mount changed while acquiring the lease");
            }
            return new WorkerWorkspaceLease(volume, expectedVolumeId, volumeKey, identityOf(lockPath),
                    lockPath, channel, lock);
        } catch (IOException | RuntimeException | Error failure) {
            if (channel != null) {
                try {
                    channel.close();
                } catch (IOException cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                }
            }
            LOCALLY_HELD.remove(lockPath);
            throw failure;
        }
    }

    /** Bind this worker's physical workspace once, independently of the configured volume UUID. */
    public UUID bindWorkspace(UUID expected, boolean registered) throws IOException {
        if (!verifyMountedVolume()) {
            throw new IOException("Worker workspace changed before binding");
        }
        Path marker = workspaceBindingPath();
        if (expected == null) {
            if (registered) {
                throw new IOException("Existing worker requires a verified workspace binding");
            }
            if (Files.notExists(marker, LinkOption.NOFOLLOW_LINKS)) {
                publishWorkspaceBinding(marker, UUID.randomUUID());
            }
        }
        UUID actual = readWorkspaceBinding(marker);
        if (expected != null && !expected.equals(actual)) {
            throw new IOException("Worker workspace binding differs from the registered volume");
        }
        // A previous attempt may have renamed the file just before losing its directory fsync.
        if (expected == null) {
            try (var parent = FileChannel.open(marker.getParent(), StandardOpenOption.READ)) {
                parent.force(true);
            }
        }
        workspaceBindingId = actual;
        return actual;
    }

    public UUID workspaceBindingId() {
        return workspaceBindingId;
    }

    private Path workspaceBindingPath() {
        return lockPath.resolveSibling("volume-binding");
    }

    private static UUID readWorkspaceBinding(Path marker) throws IOException {
        return readIdentity(marker, "Invalid worker workspace binding");
    }

    private static UUID readIdentity(Path marker, String error) throws IOException {
        try (var input = Files.newInputStream(marker, LinkOption.NOFOLLOW_LINKS)) {
            String value = new String(input.readNBytes(64), UTF_8).trim();
            UUID identity = UUID.fromString(value);
            if (identity.toString().equals(value)) {
                return identity;
            }
        } catch (IllegalArgumentException invalid) {
            throw new IOException(error, invalid);
        }
        throw new IOException(error);
    }

    private static void publishVolumeId(Path marker) throws IOException {
        Path pending = Files.createTempFile(marker.getParent(), ".hgsdlc-volume-id-", ".tmp");
        try {
            writeIdentity(pending, UUID.randomUUID());
            // First startup can race before either instance acquires a worker lease.
            try {
                Files.createLink(marker, pending);
            } catch (FileAlreadyExistsException published) {
                // Reuse the identifier published by the other instance.
            }
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    private static void publishWorkspaceBinding(Path marker, UUID identity) throws IOException {
        Path pending = Files.createTempFile(marker.getParent(), ".volume-binding-", ".tmp");
        try {
            writeIdentity(pending, identity);
            Files.move(pending, marker, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    private static void writeIdentity(Path file, UUID identity) throws IOException {
        var bytes = ByteBuffer.wrap(identity.toString().getBytes(UTF_8));
        try (var channel = FileChannel.open(file, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            while (bytes.hasRemaining()) channel.write(bytes);
            channel.force(true);
        }
    }

    public boolean isHeld() {
        return lock.isValid();
    }

    /** Recheck a mounted volume before writing. A valid lock descriptor can outlive a removed mount. */
    public boolean verifyMountedVolume() {
        try {
            if (!isHeld() || volumeKey == null || lockKey == null || !volume.toRealPath().equals(volume)
                    || !volumeKey.equals(identityOf(volume)) || !lockKey.equals(identityOf(lockPath))) {
                return false;
            }
            verifyVolume(volume, volumeId);
            return isHeld() && volumeKey.equals(identityOf(volume))
                    && (workspaceBindingId == null || workspaceBindingId.equals(readWorkspaceBinding(workspaceBindingPath())));
        } catch (IOException unavailable) {
            return false;
        }
    }

    boolean matchesMountedDirectory(BasicFileAttributes opened) {
        return opened.isDirectory() && volumeKey != null && volumeKey.equals(opened.fileKey());
    }

    private static Object identityOf(Path path) throws IOException {
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey();
    }

    public Path launchDirectory() {
        return lockPath.getParent().resolve("launches");
    }

    @Override
    public synchronized void close() throws IOException {
        if (channel.isOpen()) {
            try {
                channel.close();
            } finally {
                LOCALLY_HELD.remove(lockPath);
            }
        }
    }

    private static void verifyVolume(Path volume, UUID expectedVolumeId) throws IOException {
        try (var marker = Files.newInputStream(volume.resolve(VOLUME_ID_FILE), LinkOption.NOFOLLOW_LINKS)) {
            if (!expectedVolumeId.toString().equals(new String(marker.readNBytes(128), UTF_8).trim())) {
                throw new IOException("Worker workspace volume ID does not match the configured volume");
            }
        }
    }

    private static Path directory(Path path) throws IOException {
        try {
            Files.createDirectory(path);
        } catch (FileAlreadyExistsException existing) {
            if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Worker metadata location is not a directory", existing);
            }
        }
        try (var parent = FileChannel.open(path.getParent(), StandardOpenOption.READ)) {
            parent.force(true);
        }
        return path;
    }
}
