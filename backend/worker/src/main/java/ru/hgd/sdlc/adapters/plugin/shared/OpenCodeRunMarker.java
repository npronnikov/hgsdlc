package ru.hgd.sdlc.adapters.plugin.shared;

import ru.hgd.sdlc.application.execution.support.ContentHashing;
import ru.hgd.sdlc.domain.execution.WorkspaceCleanupReason;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** A shared profile needs an ACP cleanup even if session/new never returned an ID. */
public record OpenCodeRunMarker(Path name, BasicFileAttributes entry, String digest,
                                WorkspaceCleanupReason reason, long bytes) {
    private static final String PREFIX = ".opencode-shared-";
    private static final Pattern NAME = Pattern.compile(Pattern.quote(PREFIX)
            + "([0-9a-f]{64})(?:\\.(AGE|LOW_SPACE)\\.([0-9]{1,19}))?");
    private static final List<String> PROFILE = List.of("HOME", "XDG_DATA_HOME", "XDG_STATE_HOME", "OPENCODE_DB");

    public static String digest(String command, Map<String, String> env) throws IOException {
        StringBuilder profile = new StringBuilder(command);
        for (String key : PROFILE) {
            String value = env.getOrDefault(key, "");
            if (!value.isEmpty() && !Path.of(value).isAbsolute()) {
                throw new IOException("OpenCode profile paths must be absolute");
            }
            profile.append('\0').append(value);
        }
        // The CLI may create the DB on first use. Resolve existing ancestors so changing a
        // profile symlink cannot turn a lookup in a different, empty DB into a successful cleanup.
        String explicit = env.getOrDefault("OPENCODE_DB", "");
        String data = env.getOrDefault("XDG_DATA_HOME", "");
        Path base = data.isEmpty() ? Path.of(env.getOrDefault("HOME", System.getProperty("user.home")), ".local/share")
                : Path.of(data);
        Path db = explicit.isEmpty() ? base.resolve("opencode/opencode.db") : Path.of(explicit);
        Path existing = db;
        while (existing != null && Files.notExists(existing, NOFOLLOW_LINKS)) existing = existing.getParent();
        if (existing == null) throw new IOException("Cannot resolve OpenCode profile");
        profile.append('\0').append(existing.toRealPath().resolve(existing.relativize(db)));
        return ContentHashing.sha256Hex(profile.toString());
    }

    /** Returns the marker to confirm after initialize, or null for a Run-local database. */
    public static Path prepare(Path root, String command, Map<String, String> env, boolean local) throws IOException {
        Path directory = root.resolve(".opencode-run");
        boolean hasLocal = Files.exists(directory, NOFOLLOW_LINKS);
        Path marker = null;
        try (var markers = Files.newDirectoryStream(root, PREFIX + "*")) {
            for (Path found : markers) {
                if (marker != null || hasLocal || !found.getFileName().toString().equals(PREFIX + digest(command, env))) {
                    throw new IOException("OpenCode Run profile changed");
                }
                read(null, found.getFileName(), Files.readAttributes(found, BasicFileAttributes.class, NOFOLLOW_LINKS));
                marker = found;
            }
        }
        if (marker != null) return marker;
        if (!local && !hasLocal) return root.resolve(PREFIX + digest(command, env));

        if (!env.getOrDefault("OPENCODE_DB", "").isBlank()) {
            throw new IOException("Run-local OpenCode storage conflicts with OPENCODE_DB");
        }
        if (!hasLocal) Files.createDirectory(directory);
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) throw new IOException("Invalid OpenCode directory");
        Path database = directory.resolve("opencode.db");
        for (String suffix : List.of("", "-wal", "-shm", "-journal")) {
            Path file = directory.resolve("opencode.db" + suffix);
            if (Files.exists(file, NOFOLLOW_LINKS) && !Files.isRegularFile(file, NOFOLLOW_LINKS)) {
                throw new IOException("Invalid OpenCode database file");
            }
        }
        env.put("OPENCODE_DB", database.toString());
        return null;
    }

    public static void confirm(Path marker) throws IOException {
        if (Files.notExists(marker, NOFOLLOW_LINKS)) Files.createFile(marker);
        read(null, marker.getFileName(), Files.readAttributes(marker, BasicFileAttributes.class, NOFOLLOW_LINKS));
    }

    static boolean matches(Path name) {
        return name.toString().startsWith(PREFIX);
    }

    static OpenCodeRunMarker read(OpenCodeRunMarker previous, Path name, BasicFileAttributes entry) throws IOException {
        if (previous != null) throw new IOException("Multiple OpenCode markers");
        var match = NAME.matcher(name.toString());
        if (!match.matches() || entry == null || !entry.isRegularFile() || entry.size() != 0) {
            throw new IOException("Invalid OpenCode marker");
        }
        try {
            return new OpenCodeRunMarker(name, entry, match.group(1),
                    match.group(2) == null ? null : WorkspaceCleanupReason.valueOf(match.group(2)),
                    match.group(3) == null ? 0 : Long.parseLong(match.group(3)));
        } catch (NumberFormatException invalid) {
            throw new IOException("Invalid OpenCode cleanup size");
        }
    }

    // A low-disk prelaunch pass frees files immediately. Preserve accounting until the scheduled ACP pass.
    OpenCodeRunMarker account(SecureDirectoryStream<Path> run, WorkspaceCleanupReason current, long freed)
            throws IOException {
        if (reason != null && freed == 0) return this;
        if (freed < 0 || bytes > Long.MAX_VALUE - freed) throw new IOException("Invalid cleanup size");
        var original = reason == null ? current : reason;
        Path next = Path.of(PREFIX + digest + "." + original + "." + (bytes + freed));
        WorkspaceCleanupFilesystem.checkEntry(run, name, entry);
        run.move(name, run, next);
        return new OpenCodeRunMarker(next, entry, digest, original, bytes + freed);
    }

    void remove(SecureDirectoryStream<Path> run) throws IOException {
        WorkspaceCleanupFilesystem.checkEntry(run, name, entry);
        run.deleteFile(name);
    }
}
