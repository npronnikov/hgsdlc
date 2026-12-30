package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerGitSsh;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import static org.junit.jupiter.api.Assertions.*;
import static ru.hgd.sdlc.bootstrap.ApplicationRole.*;
import static ru.hgd.sdlc.bootstrap.WorkerProcessConfiguration.requireLandlock;

class WorkerSandboxConfigurationTest {
    @Test
    void sshRequiresDedicatedDirectoryAndLandlock(@TempDir Path temp) throws IOException {
        var root = temp.toRealPath();
        var workspace = Files.createDirectory(root.resolve("workspace"));
        assertNull(WorkerGitSsh.load("", false, workspace));
        assertNull(WorkerGitSsh.load(null, true, workspace));
        var dir = Files.createDirectory(root.resolve("team's git keys"));
        var key = Files.createFile(dir.resolve("id_ed25519"));
        Files.setPosixFilePermissions(key, PosixFilePermissions.fromString("r--------"));
        assertThrows(IllegalStateException.class, () -> WorkerGitSsh.load(dir.toString(), true, workspace));
        var hosts = Files.createFile(dir.resolve("known_hosts"));
        assertEquals(dir, WorkerGitSsh.load(dir.toString(), true, workspace).directory());
        assertThrows(IllegalStateException.class, () -> WorkerGitSsh.load(dir.toString(), false, workspace));
        for (String invalid : java.util.List.of("relative", dir + "/.", root.toString(), "/",
                Files.createSymbolicLink(root.resolve("alias"), dir).toString())) {
            var failure = assertThrows(IllegalStateException.class, () -> WorkerGitSsh.load(invalid, true, workspace));
            assertTrue(failure.getMessage().contains("HGSDLC_WORKER_GIT_SSH_DIR"));
        }
        Files.setPosixFilePermissions(key, PosixFilePermissions.fromString("rw-r-----"));
        assertThrows(IllegalStateException.class, () -> WorkerGitSsh.load(dir.toString(), true, workspace));
        Files.setPosixFilePermissions(key, PosixFilePermissions.fromString("rw-------"));
        Files.delete(hosts);
        Files.createSymbolicLink(hosts, key);
        assertThrows(IllegalStateException.class, () -> WorkerGitSsh.load(dir.toString(), true, workspace));
    }

    @Test
    void rejectsMissingOrWritableDependencyMount(@org.junit.jupiter.api.io.TempDir java.nio.file.Path writable) {
        assertThrows(java.io.IOException.class, () -> WorkerProcessConfiguration.verifyDependencies(writable));
        assertThrows(java.io.IOException.class, () -> WorkerProcessConfiguration.verifyDependencies(writable.resolve("absent")));
    }

    @Test
    void acceptsOnlyExplicitSupportedModes() {
        assertFalse(requireLandlock("off", STANDALONE, false, ""));
        assertFalse(requireLandlock("off", WORKER, true, "/delegated"));
        assertTrue(requireLandlock("landlock", WORKER, true, ""));
        assertThrows(IllegalStateException.class, () -> requireLandlock("unknown", WORKER, true, ""));
        assertThrows(IllegalStateException.class, () -> requireLandlock("landlock", STANDALONE, true, ""));
        assertThrows(IllegalStateException.class, () -> requireLandlock("landlock", WORKER, false, ""));
        assertThrows(IllegalStateException.class, () -> requireLandlock("landlock", WORKER, true, "/delegated"));
    }
}
