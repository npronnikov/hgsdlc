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
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;

/** Durable generation evidence on the worker volume. Callers hold the exclusive workspace lease. */
public final class PreviousWriterFence {
    private static final String VOLUME_MARKER = ".hgsdlc-volume-id";
    private static final String SUFFIX = ".json";
    private static final Pattern CONTAINER_ID = Pattern.compile("[0-9a-f]{64}");
    private static final int VERSION = 1;
    private static final int MAX_BYTES = 4096;
    private static final int MAX_MOUNT_INFO_BYTES = 2 * 1024 * 1024;
    private static final Path MOUNT_INFO = Path.of("/proc/self/mountinfo");

    private final Path directory;
    private final UUID volumeId;
    private final String workerId;
    private final ObjectMapper mapper;
    private final ObjectReader reader;
    private final ObjectWriter writer;
    private final ProofSource proofs;
    private final ProofSource admissions;
    private final UUID startupPodUid;

    public PreviousWriterFence(Path generationDirectory, UUID volumeId, String workerId, ObjectMapper mapper,
            Path optionalProofDirectory) throws IOException {
        this(generationDirectory, volumeId, workerId, mapper, optionalProofDirectory, null);
    }

    public PreviousWriterFence(Path generationDirectory, UUID volumeId, String workerId, ObjectMapper mapper,
            Path optionalProofDirectory, UUID startupPodUid) throws IOException {
        this(externalProofs(generationDirectory, optionalProofDirectory),
                externalProofs(generationDirectory, startupPodUid == null ? null
                        : Objects.requireNonNull(optionalProofDirectory, "proof directory").resolve("admissions")),
                startupPodUid, generationDirectory, volumeId, workerId, mapper);
    }

    PreviousWriterFence(ProofSource proofs, Path generationDirectory, UUID volumeId, String workerId,
            ObjectMapper mapper) throws IOException {
        this(proofs, ignored -> null, null, generationDirectory, volumeId, workerId, mapper);
    }

    PreviousWriterFence(ProofSource proofs, ProofSource admissions, UUID startupPodUid,
            Path generationDirectory, UUID volumeId, String workerId, ObjectMapper mapper) throws IOException {
        this.proofs = Objects.requireNonNull(proofs);
        this.admissions = Objects.requireNonNull(admissions);
        this.startupPodUid = startupPodUid;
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

    /**
     * Every locally active generation and every additional predecessor must have clean shutdown
     * evidence or trusted external fencing evidence.
     */
    public synchronized boolean allowsRecovery(Set<UUID> predecessors) throws IOException {
        var existing = readAll();
        var required = new HashSet<>(predecessors);
        existing.forEach((incarnation, state) -> {
            if (state == State.ACTIVE) {
                required.add(incarnation);
            }
        });
        for (UUID incarnation : required) {
            if (existing.get(incarnation) != State.CLEAN && !hasExternalProof(incarnation)) {
                return false;
            }
        }
        return true;
    }

    public synchronized boolean hasRecordedGenerations() throws IOException {
        return !readAll().isEmpty();
    }

    public synchronized Set<UUID> unresolvedGenerations() throws IOException {
        var active = readAll();
        active.values().removeIf(state -> state != State.ACTIVE);
        return Set.copyOf(active.keySet());
    }

    /** A gated generation can become visible in the registry before it can admit any writers. */
    public synchronized void recordPreparing(UUID incarnation) throws IOException {
        if (startupPodUid == null) {
            return;
        }
        requireRealDirectory(directory);
        if (readState(incarnation) == null) {
            publish(incarnation, State.PREPARING);
        }
    }

    public boolean allowsWriterAdmission(UUID incarnation) {
        if (startupPodUid == null) {
            return true;
        }
        try {
            byte[] contents = admissions.read(incarnation);
            if (contents == null) {
                return false;
            }
            var record = parseBoundRecord(contents, incarnation, 7);
            var container = record.path("containerId");
            return sameText(record.path("kind"), "LIVE_CONTAINER_BOUND")
                    && sameText(record.path("podUid"), startupPodUid.toString())
                    && container.isTextual() && CONTAINER_ID.matcher(container.textValue()).matches();
        } catch (IOException unavailable) {
            return false;
        }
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
     * predecessor recovery. An unjournaled predecessor requires trusted external evidence.
     */
    public synchronized void recordClean(UUID incarnation) throws IOException {
        requireRealDirectory(directory);
        var state = readState(incarnation);
        if (state == State.CLEAN) {
            forceDirectory(directory);
            return;
        }
        if (state == null && !hasExternalProof(incarnation)) {
            throw new IOException("No trusted proof for the unrecorded previous writer generation");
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
        var record = parseBoundRecord(contents, incarnation, 5);
        return switch (record.path("state").asText()) {
            case "PREPARING" -> State.PREPARING;
            case "ACTIVE" -> State.ACTIVE;
            case "CLEAN" -> State.CLEAN;
            default -> throw new IOException("Invalid previous writer generation state");
        };
    }

    private boolean hasExternalProof(UUID incarnation) {
        try {
            byte[] contents = proofs.read(incarnation);
            if (contents == null) {
                return false;
            }
            String kind = parseBoundRecord(contents, incarnation, 5).path("kind").asText();
            return kind.equals("CONTAINER_TERMINATED") || kind.equals("STORAGE_FENCED");
        } catch (IOException unavailable) {
            // Missing, unreadable, malformed and misbound external files cannot authorize recovery.
            return false;
        }
    }

    private JsonNode parseBoundRecord(byte[] contents, UUID incarnation, int fields) throws IOException {
        if (contents.length > MAX_BYTES) {
            throw new IOException("Previous writer record exceeded its size limit");
        }
        JsonNode node;
        try {
            node = reader.readTree(UTF_8.newDecoder().decode(ByteBuffer.wrap(contents)).toString());
        } catch (IOException invalid) {
            throw new IOException("Invalid previous writer record");
        }
        if (node == null || !node.isObject() || node.size() != fields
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

    private static ProofSource externalProofs(Path journal, Path configuredRoot) throws IOException {
        if (configuredRoot == null) {
            return ignored -> null;
        }
        Path root = absolute(configuredRoot);
        if (root.startsWith(workspaceRoot(absolute(journal)))) {
            throw new IOException("Previous writer proof directory is inside the writable worker workspace");
        }
        return incarnation -> {
            requireRealDirectory(root);
            Path proof = root.resolve(incarnation + SUFFIX);
            if (!Files.isRegularFile(proof, NOFOLLOW_LINKS) || !readOnlyProofMount(root, proof)) {
                return null;
            }
            return readFile(proof);
        };
    }

    private static boolean readOnlyProofMount(Path root, Path proof) throws IOException {
        if (!"Linux".equals(System.getProperty("os.name"))) {
            return Files.getFileStore(root).isReadOnly() && Files.getFileStore(proof).isReadOnly();
        }
        // The JDK's FileStore lookup on Linux can report a regular file's parent mount.
        // Consult the namespace mount table for both the directory and exact proof file.
        try (var input = Files.newInputStream(MOUNT_INFO)) {
            byte[] data = input.readNBytes(MAX_MOUNT_INFO_BYTES + 1);
            if (data.length > MAX_MOUNT_INFO_BYTES) {
                return false;
            }
            String[] mounts = new String(data, UTF_8).split("\n");
            return onReadOnlyMount(root, mounts) && onReadOnlyMount(proof, mounts);
        }
    }

    static boolean onReadOnlyMount(Path target, String[] mounts) {
        int depth = -1;
        boolean readOnly = false;
        for (String line : mounts) {
            // Fields 5 and 6 are the mount point and its per-mount options.
            String[] fields = line.split(" ", 7);
            if (fields.length < 6) {
                return false;
            }
            Path mount = Path.of(fields[4].replace("\\040", " ").replace("\\011", "\t")
                    .replace("\\012", "\n").replace("\\134", "\\"));
            if (!mount.isAbsolute() || !target.startsWith(mount)) {
                continue;
            }
            boolean mountReadOnly = Arrays.asList(fields[5].split(",")).contains("ro");
            if (mount.getNameCount() > depth) {
                depth = mount.getNameCount();
                readOnly = mountReadOnly;
            } else if (mount.getNameCount() == depth) {
                // Refuse ambiguous stacked mounts if any matching mount is writable.
                readOnly &= mountReadOnly;
            }
        }
        return readOnly;
    }

    private static Path workspaceRoot(Path journal) throws IOException {
        Path parent = journal.getParent();
        if (parent == null) {
            throw new IOException("Previous writer journal requires a worker metadata directory");
        }
        for (Path ancestor = parent; ancestor != null; ancestor = ancestor.getParent()) {
            try {
                Files.readAttributes(ancestor.resolve(VOLUME_MARKER), BasicFileAttributes.class, NOFOLLOW_LINKS);
                return ancestor;
            } catch (NoSuchFileException absent) {
                // Metadata can be nested beneath the marked volume root.
            }
        }
        return parent;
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

    @FunctionalInterface
    interface ProofSource {
        byte[] read(UUID incarnation) throws IOException;
    }

    private enum State { PREPARING, ACTIVE, CLEAN }
}
