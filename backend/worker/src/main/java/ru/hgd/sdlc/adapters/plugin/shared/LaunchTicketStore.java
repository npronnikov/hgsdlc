package ru.hgd.sdlc.adapters.plugin.shared;

import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;

public class LaunchTicketStore {
    private final Path directory;
    private final UUID instanceId;
    private final String workerId;
    private final ObjectMapper mapper;

    public LaunchTicketStore(Path directory, UUID instanceId, String workerId, ObjectMapper mapper) throws IOException {
        this.directory = directory.toAbsolutePath().normalize();
        this.instanceId = instanceId;
        this.workerId = workerId;
        this.mapper = mapper;
        try {
            Files.createDirectory(this.directory);
            flushDirectory(this.directory.getParent());
        } catch (FileAlreadyExistsException existing) {
            if (!Files.isDirectory(this.directory, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Launch ticket location is not a worker directory", existing);
            }
        }
    }

    public void persist(LaunchTicket ticket) throws IOException {
        requireOwnTicket(ticket);
        publish(path(ticket.launchId()), mapper.writeValueAsBytes(ticket));
    }

    void recordProcessIdentity(LaunchTicket ticket, PosixProcessIdentity identity) throws IOException {
        requireStored(ticket);
        publish(identityPath(ticket.launchId()), mapper.writeValueAsBytes(identity));
    }

    Optional<PosixProcessIdentity> readProcessIdentity(LaunchTicket ticket) throws IOException {
        requireStored(ticket);
        try (var input = Files.newInputStream(identityPath(ticket.launchId()), LinkOption.NOFOLLOW_LINKS)) {
            var identity = mapper.readValue(input, PosixProcessIdentity.class);
            if (identity == null) {
                throw new IOException("Empty process identity in the launch store");
            }
            return Optional.of(identity);
        } catch (NoSuchFileException notRecorded) {
            return Optional.empty();
        }
    }

    void recordSupervisorStart(LaunchTicket ticket, long helperPid) throws IOException {
        requireStored(ticket);
        if (helperPid <= 1) {
            throw new IllegalArgumentException("Invalid process supervisor PID");
        }
        var intent = mapper.createObjectNode().put("protocolVersion", 1)
                .put("phase", "START_INTENT").put("helperPid", helperPid);
        publish(supervisorPath(ticket.launchId()), mapper.writeValueAsBytes(intent));
    }

    boolean isSupervisorLaunch(LaunchTicket ticket) throws IOException {
        try {
            Files.readAttributes(supervisorPath(ticket.launchId()), BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            return true;
        } catch (NoSuchFileException absent) {
            return false;
        }
    }

    private void publish(Path destination, byte[] bytes) throws IOException {
        var buffer = ByteBuffer.wrap(bytes);
        Path pending = Files.createTempFile(directory, ".launch-", ".pending");
        try {
            try (var file = FileChannel.open(pending, StandardOpenOption.WRITE)) {
                while (buffer.hasRemaining()) {
                    file.write(buffer);
                }
                file.force(true);
            }
            // Publishing a link is atomic and refuses to replace an existing launch ID.
            Files.createLink(destination, pending);
            try {
                flushDirectory(directory);
            } catch (IOException failure) {
                throw new LinkedPublicationException(failure);
            }
        } finally {
            try {
                Files.deleteIfExists(pending);
            } catch (IOException ignored) {
                // A staging file cannot authorize a launch and is ignored by readAll.
            }
        }
    }

    static final class LinkedPublicationException extends IOException {
        LinkedPublicationException(IOException cause) {
            super("Could not confirm durable launch metadata", cause);
        }
    }

    String linuxGroupName() {
        return "hgsdlc-" + ChecksumUtil.sha256(instanceId + "|" + workerId);
    }

    void verifyLinuxRoot(Path root) throws IOException {
        Path binding = directory.resolve("cgroup-root");
        try (var input = Files.newInputStream(binding, LinkOption.NOFOLLOW_LINKS)) {
            if (!root.toString().equals(new String(input.readNBytes(4096), UTF_8))) {
                throw new IOException("Bound Linux cgroup root differs from the configured root");
            }
        } catch (NoSuchFileException unbound) {
            // The first successful native spawn probe establishes the binding.
        }
    }

    void bindLinuxRoot(Path root) throws IOException {
        try {
            publish(directory.resolve("cgroup-root"), root.toString().getBytes(UTF_8));
        } catch (FileAlreadyExistsException present) {
            verifyLinuxRoot(root);
        }
    }

    public synchronized List<LaunchTicket> readAll() throws IOException {
        var tickets = new ArrayList<LaunchTicket>();
        try (var entries = Files.newDirectoryStream(directory, "*.json")) {
            for (Path entry : entries) {
                tickets.add(read(entry));
            }
        }
        return List.copyOf(tickets);
    }

    LaunchTicket requireStored(LaunchTicket expected) throws IOException {
        LaunchTicket stored = read(path(expected.launchId()));
        if (!stored.equals(expected)) {
            throw new IOException("Launch ticket does not match the stored process identity");
        }
        return stored;
    }

    synchronized void retire(LaunchTicket ticket) throws IOException {
        requireOwnTicket(ticket);
        try {
            requireStored(ticket);
        } catch (NoSuchFileException priorRetirement) {
            // A confirmed exit can have deleted the ticket before the directory sync
            // was interrupted. Finish the durable retirement on a retry.
            flushDirectory(directory);
            return;
        }
        Files.deleteIfExists(identityPath(ticket.launchId()));
        Files.deleteIfExists(supervisorPath(ticket.launchId()));
        Files.delete(path(ticket.launchId()));
        flushDirectory(directory);
    }

    private LaunchTicket read(Path file) throws IOException {
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            LaunchTicket stored = mapper.readValue(input, LaunchTicket.class);
            if (stored == null || !path(stored.launchId()).equals(file)) {
                throw new IOException("Launch ticket does not match its stored ID");
            }
            requireOwnTicket(stored);
            return stored;
        }
    }

    private void requireOwnTicket(LaunchTicket ticket) throws IOException {
        if (!instanceId.equals(ticket.instanceId()) || !workerId.equals(ticket.workerId())) {
            throw new IOException("Launch ticket belongs to another installation or worker");
        }
    }

    private Path path(UUID launchId) {
        return directory.resolve(launchId + ".json");
    }

    private Path identityPath(UUID launchId) {
        return directory.resolve(launchId + ".identity");
    }

    private Path supervisorPath(UUID launchId) {
        return directory.resolve(launchId + ".supervisor");
    }

    private void flushDirectory(Path directory) throws IOException {
        try (var entries = FileChannel.open(directory, StandardOpenOption.READ)) {
            entries.force(true);
        }
    }
}
