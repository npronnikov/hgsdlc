package ru.hgd.sdlc.adapters.plugin.agent.acp;

import org.springframework.util.FileSystemUtils;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Shared OpenCode profiles contain credentials as well as sessions. Only the CLI may mutate them. */
public final class OpenCodeSessionCleanup {
    private final AcpProcessLauncher launcher;
    private final AcpProcessManager manager;

    public OpenCodeSessionCleanup(AcpProcessLauncher launcher, AcpProcessManager manager) {
        this.launcher = launcher;
        this.manager = manager;
    }

    public void clean(Path runRoot, String expectedDigest, BooleanSupplier admitted) throws IOException {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        try {
            checkAdmission(admitted);
            UUID slot = manager.acquireTransientSlot();
            Path temp = null;
            boolean deferred = false;
            try {
                temp = Files.createTempDirectory("hgsdlc-opencode-cleanup-");
                var process = launcher.startOpenCodeCleanup(temp, slot, expectedDigest, remaining(deadline));
                try {
                    deleteSessions(process.connection(), runRoot, deadline, admitted);
                } finally {
                    launcher.stop(process);
                }
            } catch (AcpProcessLauncher.ManagedStopUnconfirmed pending) {
                Path workspace = temp;
                deferred = true;
                launcher.deferCleanup(pending.started(), () -> release(slot, workspace));
                throw pending;
            } finally {
                if (!deferred) release(slot, temp);
            }
        } catch (RuntimeException failure) {
            // RPC errors and CLI diagnostics may contain credentials.
            throw new IOException("OpenCode session cleanup unavailable");
        }
    }

    private static void deleteSessions(AcpClientSideConnection connection, Path runRoot, long deadline,
            BooleanSupplier admitted) throws IOException {
        connection.requireOpenCodeSessionCleanup();
        for (String id : sessions(connection, runRoot, deadline)) {
            checkAdmission(admitted);
            try {
                connection.deleteSession(id, remaining(deadline));
            } catch (AcpRuntimeException ex) {
                // Deleting a parent may already have removed a child. Verify absence below.
                if (!Integer.valueOf(-32002).equals(ex.getDetails().get("agent_error_code"))) throw ex;
            }
        }
        if (!sessions(connection, runRoot, deadline).isEmpty()) {
            throw new IOException("OpenCode sessions remain");
        }
        checkAdmission(admitted);
    }

    private void release(UUID slot, Path temp) {
        manager.releaseTransientSlot(slot);
        if (temp != null) FileSystemUtils.deleteRecursively(temp.toFile());
    }

    private static Set<String> sessions(AcpClientSideConnection connection, Path root, long deadline) throws IOException {
        var seen = new LinkedHashMap<String, Path>();
        var cursors = new HashSet<String>();
        String cursor = null;
        do {
            var page = connection.listSessions(root, cursor, remaining(deadline));
            if (page == null || !page.path("sessions").isArray()) throw new IOException("Invalid OpenCode session list");
            for (var session : page.path("sessions")) {
                String id = session.path("sessionId").textValue();
                String cwd = session.path("cwd").textValue();
                if (id == null || id.isBlank() || cwd == null) throw new IOException("Invalid OpenCode session");
                Path path = Path.of(cwd);
                Path previous = seen.putIfAbsent(id, path);
                if (!path.isAbsolute() || !path.equals(path.normalize()) || (previous != null && !previous.equals(path))) {
                    throw new IOException("Ambiguous OpenCode session directory");
                }
            }
            cursor = page.path("nextCursor").textValue();
            if (page.hasNonNull("nextCursor") && (cursor == null || cursor.isBlank() || !cursors.add(cursor))) {
                throw new IOException("Invalid OpenCode cursor");
            }
        } while (cursor != null);
        seen.values().removeIf(path -> !path.equals(root));
        return seen.keySet();
    }

    private static void checkAdmission(BooleanSupplier admitted) throws IOException {
        if (!admitted.getAsBoolean()) throw new IOException("Worker lost cleanup admission");
    }

    private static Duration remaining(long deadline) throws IOException {
        long nanos = deadline - System.nanoTime();
        if (nanos <= 0 || Thread.currentThread().isInterrupted()) throw new IOException("OpenCode cleanup interrupted");
        return Duration.ofNanos(nanos);
    }
}
