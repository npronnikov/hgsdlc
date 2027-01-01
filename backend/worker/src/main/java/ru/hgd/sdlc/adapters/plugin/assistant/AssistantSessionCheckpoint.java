package ru.hgd.sdlc.adapters.plugin.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpSessionStore.SessionDedupState;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

/**
 * An encrypted DB checkpoint contains one provider transcript, never a tarball of the
 * agent home. Rebuild the destination from the provider and ID, not an archive path.
 * A remote agent can have no local file at all and resume by ID alone.
 */
record AssistantSessionCheckpoint(Path workspace, String agent, String sessionId) {
    private static final int VERSION = 1;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern CODEX_TIMESTAMP = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}-[0-9]{2}-[0-9]{2}");

    byte[] capture(String bridge, String version, SessionDedupState dedup) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeInt(VERSION);
            out.writeUTF(agent);
            out.writeUTF(sessionId);
            out.writeUTF(bridge == null ? "" : bridge);
            out.writeUTF(version == null ? "" : version);
            out.writeUTF(workspace.toString());
            synchronized (dedup.offsets) {
                out.writeLong(dedup.cumulative.get());
                out.writeInt(dedup.offsets.size());
                for (var entry : dedup.offsets.entrySet()) {
                    out.writeUTF(entry.getKey());
                    out.writeLong(entry.getValue());
                }
            }
            Path file = findSessionFile();
            out.writeBoolean(file != null);
            if (file != null) {
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !file.toRealPath().equals(file)
                        || file.getFileSystem().supportedFileAttributeViews().contains("unix")
                        && !Integer.valueOf(1).equals(Files.getAttribute(file, "unix:nlink", NOFOLLOW_LINKS))) {
                    throw invalid();
                }
                if ("codex".equals(agent)) out.writeUTF(timestamp(file));
                try (var input = Files.newInputStream(file, NOFOLLOW_LINKS)) {
                    if (input.transferTo(out) == 0) throw invalid();
                }
            }
        }
        return bytes.toByteArray();
    }

    /** Restore before spawning the CLI. The authenticated envelope is bound to the conversation and revision. */
    String restore(byte[] bytes, SessionDedupState dedup) throws IOException {
        if (bytes == null || bytes.length == 0) return "";
        try (var input = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (input.readInt() != VERSION || !input.readUTF().equals(agent) || !input.readUTF().equals(sessionId)) {
                throw invalid();
            }
            var bridge = input.readUTF();
            input.readUTF(); // Bridge version for diagnostics. The bridge decides compatibility on session/load.
            var original = input.readUTF();
            dedup.cumulative.set(input.readLong());
            int count = input.readInt();
            if (count < 0 || count > AssistantAcpSessionStore.MAX_DEDUP_OFFSET_ENTRIES) throw invalid();
            for (int i = 0; i < count; i++) dedup.offsets.put(input.readUTF(), input.readLong());
            if (input.readBoolean()) {
                Path target = sessionFile("codex".equals(agent) ? input.readUTF() : null);
                ensureDirectory(target.getParent(), true);
                if (input.available() == 0) throw invalid();
                try (var output = Files.newOutputStream(target, CREATE_NEW, NOFOLLOW_LINKS)) {
                    if (workspace.toString().equals(original) || "codex".equals(agent)) {
                        input.transferTo(output);
                    } else {
                        relocate(input, output, original);
                    }
                }
            }
            if (input.read() != -1) throw invalid();
            return bridge;
        }
    }

    // Qwen checks each session's recorded cwd against its project. Only update metadata,
    // leaving text in old prompts and responses alone when the worker volume has moved.
    private void relocate(DataInputStream input, OutputStream output, String original) throws IOException {
        var lines = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        for (String line; (line = lines.readLine()) != null; ) {
            if (line.isBlank()) continue;
            if (!(JSON.readTree(line) instanceof ObjectNode record)) throw invalid();
            if (original.equals(record.path("cwd").textValue())) {
                record.put("cwd", workspace.toString());
                line = JSON.writeValueAsString(record);
            }
            output.write(line.getBytes(StandardCharsets.UTF_8));
            output.write('\n');
        }
    }

    private Path findSessionFile() throws IOException {
        if (!"codex".equals(agent)) {
            Path file = sessionFile(null);
            if (!ensureDirectory(file.getParent(), false) || Files.notExists(file, NOFOLLOW_LINKS)) return null;
            return file;
        }
        Path sessions = storage().resolve("sessions");
        if (!ensureDirectory(sessions, false)) return null;
        Path found = null;
        try (var paths = Files.walk(sessions, 4)) {
            for (var iterator = paths.iterator(); iterator.hasNext(); ) {
                Path file = iterator.next();
                if (Files.isSymbolicLink(file)) throw invalid();
                String name = file.getFileName().toString();
                if (!name.startsWith("rollout-") || !name.endsWith("-" + sessionId + ".jsonl")) continue;
                if (found != null || !sessionFile(timestamp(file)).equals(file)) throw invalid();
                found = file;
            }
        }
        return found;
    }

    private String timestamp(Path file) throws IOException {
        var name = file.getFileName().toString();
        int end = name.length() - ("-" + sessionId + ".jsonl").length();
        if (end < "rollout-".length()) throw invalid();
        return name.substring("rollout-".length(), end);
    }

    private Path sessionFile(String timestamp) throws IOException {
        if (!sessionId.matches("[a-zA-Z0-9_-]+")) throw invalid();
        if ("codex".equals(agent)) {
            if (!CODEX_TIMESTAMP.matcher(timestamp).matches()) throw invalid();
            return storage().resolve("sessions").resolve(timestamp.substring(0, 4))
                    .resolve(timestamp.substring(5, 7)).resolve(timestamp.substring(8, 10))
                    .resolve("rollout-" + timestamp + "-" + sessionId + ".jsonl");
        }
        String cwd = workspace.toString();
        if (java.io.File.separatorChar == '\\' && !"claude".equals(agent)) cwd = cwd.toLowerCase(Locale.ROOT);
        Path project = storage().resolve("projects").resolve(cwd.replaceAll("[^a-zA-Z0-9]", "-"));
        return ("claude".equals(agent) ? project : project.resolve("chats")).resolve(sessionId + ".jsonl");
    }

    private Path storage() throws IOException {
        String relative = RunWorkspacePaths.AGENT_STORAGE.get(agent);
        if (relative == null) throw invalid();
        return workspace.resolve(relative);
    }

    private boolean ensureDirectory(Path directory, boolean create) throws IOException {
        Path current = workspace;
        if (!workspace.toRealPath().equals(workspace)) throw invalid();
        for (Path component : workspace.relativize(directory)) {
            current = current.resolve(component);
            if (Files.notExists(current, NOFOLLOW_LINKS)) {
                if (!create) return false;
                Files.createDirectory(current);
            }
            if (!Files.isDirectory(current, NOFOLLOW_LINKS) || !current.toRealPath().equals(current)) throw invalid();
        }
        return true;
    }

    private static IOException invalid() {
        return new IOException("Invalid assistant session state");
    }
}
