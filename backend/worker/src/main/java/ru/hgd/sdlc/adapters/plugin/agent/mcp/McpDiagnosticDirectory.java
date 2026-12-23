package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import lombok.extern.slf4j.Slf4j;
import org.springframework.util.FileSystemUtils;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;

/** A crash releases the lock, so another instance can reclaim the private agent files. */
@Slf4j
record McpDiagnosticDirectory(Path path, FileChannel channel) implements AutoCloseable {
    private static final String PREFIX = ".mcp-check-";
    private static final String MARKER = ".hgsdlc-mcp.lock";

    // On POSIX, closing a second descriptor for the marker can release this JVM's lock.
    private static final Set<Path> LOCALLY_HELD = ConcurrentHashMap.newKeySet();

    static McpDiagnosticDirectory create(Path root) throws IOException {
        var path = Files.createTempDirectory(Files.createDirectories(root).toRealPath(), PREFIX);
        LOCALLY_HELD.add(path);
        FileChannel channel = null;
        try {
            channel = FileChannel.open(path.resolve(MARKER), CREATE_NEW, WRITE);
            channel.lock();
            return new McpDiagnosticDirectory(path, channel);
        } catch (IOException | RuntimeException e) {
            LOCALLY_HELD.remove(path);
            if (channel != null) channel.close();
            throw e;
        }
    }

    static void cleanAbandoned(Path root) throws IOException {
        if (!Files.isDirectory(root)) return;
        try (var entries = Files.newDirectoryStream(root.toRealPath(), PREFIX + "*")) {
            for (var entry : entries) {
                var marker = entry.resolve(MARKER);
                if (!Files.isDirectory(entry, NOFOLLOW_LINKS) || !Files.isRegularFile(marker, NOFOLLOW_LINKS)) continue;
                if (!LOCALLY_HELD.add(entry)) continue;
                try (var channel = FileChannel.open(marker, WRITE, NOFOLLOW_LINKS);
                     var lock = channel.tryLock()) {
                    if (lock != null) deleteContents(entry);
                } catch (OverlappingFileLockException ignored) {
                    // The owner is a check in this process.
                } catch (IOException e) {
                    log.warn("Cannot remove abandoned MCP diagnostic directory {}", entry, e);
                } finally {
                    LOCALLY_HELD.remove(entry);
                }
            }
        }
    }

    // Keep the marker and its lock until all credentials are gone, even if a deletion fails.
    private static void deleteContents(Path directory) throws IOException {
        var marker = directory.resolve(MARKER);
        try (var entries = Files.newDirectoryStream(directory)) {
            for (var entry : entries) {
                if (!entry.equals(marker)) FileSystemUtils.deleteRecursively(entry);
            }
        }
        Files.deleteIfExists(marker);
        Files.deleteIfExists(directory);
    }

    @Override
    public void close() {
        try (channel) {
            deleteContents(path);
        } catch (IOException e) {
            log.warn("Cannot remove MCP diagnostic directory {}", path, e);
        } finally {
            LOCALLY_HELD.remove(path);
        }
    }
}
