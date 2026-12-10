package ru.hgd.sdlc.adapters.plugin.shared;

import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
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
            return isHeld() && volumeKey.equals(identityOf(volume));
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
