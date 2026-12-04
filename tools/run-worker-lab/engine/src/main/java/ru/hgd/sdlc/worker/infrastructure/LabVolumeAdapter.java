package ru.hgd.sdlc.worker.infrastructure;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class LabVolumeAdapter implements AutoCloseable {
    private final Path root;
    private final String workerId;
    private FileChannel channel;
    private FileLock lock;

    public LabVolumeAdapter(@Value("${lab.volume}") String volume, @Value("${lab.worker-id}") String workerId) {
        if (!workerId.matches("[a-z0-9-]+/[a-z0-9-]+")) {
            throw new IllegalArgumentException("Worker id must be dc/stable-name");
        }
        this.root = Path.of(volume).toAbsolutePath().normalize();
        this.workerId = workerId;
    }

    public UUID acquire() throws IOException {
        Files.createDirectories(root);
        channel = FileChannel.open(root.resolve(".worker-lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        lock = channel.tryLock();
        if (lock == null) throw new IllegalStateException("Volume is held by another JVM");
        Path identity = root.resolve("identity");
        if (!Files.exists(identity)) {
            Files.writeString(identity, workerId + "\n" + UUID.randomUUID(), StandardOpenOption.CREATE_NEW);
        }
        var lines = Files.readAllLines(identity);
        if (lines.size() != 2 || !workerId.equals(lines.getFirst())) {
            throw new IllegalStateException("Volume belongs to a different worker");
        }
        return UUID.fromString(lines.get(1));
    }

    public Path root() { return root; }
    public Path processes() { return root.resolve("processes"); }

    @Override
    public void close() throws IOException {
        if (lock != null && lock.isValid()) lock.close();
        if (channel != null) channel.close();
    }
}
