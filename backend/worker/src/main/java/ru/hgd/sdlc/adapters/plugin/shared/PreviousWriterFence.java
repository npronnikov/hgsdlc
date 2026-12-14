package ru.hgd.sdlc.adapters.plugin.shared;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;

/** Durable generation evidence on the worker volume. Callers hold the exclusive workspace lease. */
public final class PreviousWriterFence {
    private static final String SUFFIX = ".json";
    private static final int VERSION = 1;
    private static final int MAX_BYTES = 4096;

    private final Path directory;
    private final UUID volumeId;
    private final String workerId;
    private final ObjectMapper mapper;
    private final ObjectReader reader;
    private final ObjectWriter writer;

    public PreviousWriterFence(Path generationDirectory, UUID volumeId, String workerId, ObjectMapper mapper)
            throws IOException {
        this.directory = absolute(generationDirectory);
        this.volumeId = Objects.requireNonNull(volumeId, "workspace volume ID");
        if (workerId == null || workerId.isBlank()) {
            throw new IllegalArgumentException("Worker ID is required for a previous writer fence");
        }
        this.workerId = workerId;
        this.mapper = Objects.requireNonNull(mapper);
        this.reader = mapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
        this.writer = mapper.writer().without(SerializationFeature.INDENT_OUTPUT);

        var parent = directory.getParent();
        if (parent == null) {
            throw new IOException("Previous writer journal requires a worker metadata directory");
        }
        requireRealDirectory(parent);
        try {
            Files.createDirectory(directory,
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        } catch (FileAlreadyExistsException existing) {
            // Validate an existing journal before using it.
        }
        requireRealDirectory(directory);
        forceDirectory(parent);
    }

    public synchronized boolean hasRecordedGenerations() throws IOException {
        return !readAll().isEmpty();
    }

    public synchronized Set<UUID> unresolvedGenerations() throws IOException {
        return unresolvedGenerations(Set.of());
    }

    public synchronized Set<UUID> unresolvedGenerations(Set<UUID> predecessors) throws IOException {
        var existing = readAll();
        var unresolved = new HashSet<>(predecessors);
        existing.forEach((incarnation, state) -> {
            if (state == State.ACTIVE) {
                unresolved.add(incarnation);
            } else if (state == State.CLEAN) {
                unresolved.remove(incarnation);
            }
        });
        return Set.copyOf(unresolved);
    }

    /** Publish the intent to admit writers before any writer is admitted for this incarnation. */
    public synchronized void recordActive(UUID incarnation) throws IOException {
        requireRealDirectory(directory);
        var state = readState(incarnation);
        if (state == null || state == State.PREPARING) {
            publish(incarnation, State.ACTIVE);
        } else {
            // Retry a prior publication that may have failed while forcing the directory.
            forceDirectory(directory);
        }
    }

    /**
     * The owner writes this only after proving current writers have stopped or after a fenced
     * predecessor recovery. The caller must record the generation before retiring its tickets.
     */
    public synchronized void recordClean(UUID incarnation) throws IOException {
        requireRealDirectory(directory);
        var state = readState(incarnation);
        if (state == State.CLEAN) {
            forceDirectory(directory);
            return;
        }
        if (state == null) {
            throw new IOException("Previous writer generation was not recorded");
        }
        publish(incarnation, State.CLEAN);
    }

    private Map<UUID, State> readAll() throws IOException {
        requireRealDirectory(directory);
        var states = new HashMap<UUID, State>();
        try (var markers = Files.newDirectoryStream(directory, "*" + SUFFIX)) {
            for (Path marker : markers) {
                String filename = marker.getFileName().toString();
                UUID incarnation = markerIncarnation(filename);
                states.put(incarnation, parseState(incarnation, readFile(marker)));
            }
        } catch (DirectoryIteratorException failed) {
            throw failed.getCause();
        }
        return states;
    }

    private State readState(UUID incarnation) throws IOException {
        try {
            return parseState(incarnation, readFile(marker(incarnation)));
        } catch (NoSuchFileException absent) {
            return null;
        }
    }

    private State parseState(UUID incarnation, byte[] contents) throws IOException {
        var record = parseBoundRecord(contents, incarnation);
        return switch (record.path("state").asText()) {
            case "PREPARING" -> State.PREPARING;
            case "ACTIVE" -> State.ACTIVE;
            case "CLEAN" -> State.CLEAN;
            default -> throw new IOException("Invalid previous writer generation state");
        };
    }

    private JsonNode parseBoundRecord(byte[] contents, UUID incarnation) throws IOException {
        if (contents.length > MAX_BYTES) {
            throw new IOException("Previous writer record exceeded its size limit");
        }
        JsonNode node;
        try {
            node = reader.readTree(UTF_8.newDecoder().decode(ByteBuffer.wrap(contents)).toString());
        } catch (IOException invalid) {
            throw new IOException("Invalid previous writer record");
        }
        if (node == null || !node.isObject() || node.size() != 5
                || !node.path("version").isIntegralNumber() || !node.path("version").canConvertToInt()
                || node.path("version").intValue() != VERSION
                || !sameText(node.path("workerId"), workerId)
                || !sameText(node.path("volumeId"), volumeId.toString())
                || !sameText(node.path("incarnationId"), incarnation.toString())) {
            throw new IOException("Previous writer record does not match the worker, volume and incarnation");
        }
        return node;
    }

    private static boolean sameText(JsonNode value, String expected) {
        return value.isTextual() && expected.equals(value.textValue());
    }

    private void publish(UUID incarnation, State state) throws IOException {
        var value = mapper.createObjectNode().put("version", VERSION).put("workerId", workerId)
                .put("volumeId", volumeId.toString()).put("incarnationId", incarnation.toString())
                .put("state", state.name());
        byte[] contents = writer.writeValueAsBytes(value);
        if (contents.length > MAX_BYTES) {
            throw new IOException("Previous writer record exceeded its size limit");
        }
        Path pending = Files.createTempFile(directory, ".generation-", ".pending",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try {
            try (var file = FileChannel.open(pending, WRITE, NOFOLLOW_LINKS)) {
                var bytes = ByteBuffer.wrap(contents);
                while (bytes.hasRemaining()) {
                    file.write(bytes);
                }
                file.force(true);
            }
            Files.move(pending, marker(incarnation), ATOMIC_MOVE, REPLACE_EXISTING);
            forceDirectory(directory);
        } finally {
            Files.deleteIfExists(pending);
        }
    }

    private Path marker(UUID incarnation) {
        return directory.resolve(Objects.requireNonNull(incarnation, "incarnation ID") + SUFFIX);
    }

    private static UUID markerIncarnation(String filename) throws IOException {
        try {
            var id = UUID.fromString(filename.substring(0, filename.length() - SUFFIX.length()));
            if ((id + SUFFIX).equals(filename)) {
                return id;
            }
        } catch (IllegalArgumentException invalid) {
            // Reject everything except canonical UUID filenames in the journal.
        }
        throw new IOException("Invalid previous writer generation filename");
    }

    private static byte[] readFile(Path file) throws IOException {
        if (!Files.readAttributes(file, BasicFileAttributes.class, NOFOLLOW_LINKS).isRegularFile()) {
            throw new IOException("Previous writer evidence must be a regular file");
        }
        try (var input = Files.newInputStream(file, READ, NOFOLLOW_LINKS)) {
            return input.readNBytes(MAX_BYTES + 1);
        }
    }

    private static Path absolute(Path path) {
        return path.toAbsolutePath().normalize();
    }

    private static void requireRealDirectory(Path path) throws IOException {
        if (!Files.isDirectory(path, NOFOLLOW_LINKS) || !path.equals(path.toRealPath())) {
            throw new IOException("Previous writer metadata path must be a directory without symlinks");
        }
    }

    private static void forceDirectory(Path path) throws IOException {
        try (var directory = FileChannel.open(path, READ, NOFOLLOW_LINKS)) {
            directory.force(true);
        }
    }

    private enum State { PREPARING, ACTIVE, CLEAN }
}
