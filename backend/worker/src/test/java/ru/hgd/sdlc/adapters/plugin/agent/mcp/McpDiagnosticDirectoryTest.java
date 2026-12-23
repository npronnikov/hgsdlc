package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class McpDiagnosticDirectoryTest {
    @TempDir Path root;

    @Test
    void localCleanupDoesNotReleaseActiveLockForAnotherWorker() throws Exception {
        try (var active = McpDiagnosticDirectory.create(root)) {
            McpDiagnosticDirectory.cleanAbandoned(root);
            var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-cp", System.getProperty("java.class.path"), McpDiagnosticDirectoryTest.class.getName(),
                    root.toString()).inheritIO().start();
            try {
                assertTrue(child.waitFor(10, java.util.concurrent.TimeUnit.SECONDS));
                assertEquals(0, child.exitValue());
                assertTrue(Files.exists(active.path().resolve(".hgsdlc-mcp.lock")));
            } finally {
                child.destroyForcibly();
            }
        }
    }

    public static void main(String[] args) throws Exception {
        McpDiagnosticDirectory.cleanAbandoned(Path.of(args[0]));
    }

    @Test
    void failedCleanupRetainsTheMarkerForRetry() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.getFileStore(root).supportsFileAttributeView("posix"));
        var check = McpDiagnosticDirectory.create(root);
        var locked = Files.createDirectory(check.path().resolve("credentials"));
        Files.writeString(locked.resolve("token"), "fixture");
        var permissions = Files.getPosixFilePermissions(locked);
        try {
            Files.setPosixFilePermissions(locked, java.util.Set.of());
            org.junit.jupiter.api.Assumptions.assumeFalse(Files.isWritable(locked));
            check.close();
            assertTrue(Files.exists(check.path().resolve(".hgsdlc-mcp.lock")));
        } finally {
            if (Files.exists(locked)) Files.setPosixFilePermissions(locked, permissions);
            check.channel().close();
        }
        McpDiagnosticDirectory.cleanAbandoned(root);
        assertFalse(Files.exists(check.path()));
    }

    @Test
    void cleanupRemovesOnlyAbandonedChecksAndDoesNotFollowLinks() throws Exception {
        Path other = Files.createDirectory(root.resolve(".mcp-check-123"));
        Path outside = Files.createDirectory(root.resolve("repository"));
        Path abandoned;
        try (var active = McpDiagnosticDirectory.create(root)) {
            abandoned = Files.createTempDirectory(root, ".mcp-check-");
            Files.createFile(abandoned.resolve(".hgsdlc-mcp.lock"));
            Files.writeString(abandoned.resolve("credentials"), "fixture");
            Files.createSymbolicLink(abandoned.resolve("link"), outside);
            Files.createSymbolicLink(root.resolve(".mcp-check-456"), outside);
            Files.writeString(outside.resolve(".hgsdlc-mcp.lock"), "");
            McpDiagnosticDirectory.cleanAbandoned(root);
            assertFalse(Files.exists(abandoned));
            assertTrue(Files.exists(active.path()));
            assertTrue(Files.exists(other));
            assertTrue(Files.exists(outside.resolve(".hgsdlc-mcp.lock")));
            assertTrue(Files.isSymbolicLink(root.resolve(".mcp-check-456")));
        }
    }
}
