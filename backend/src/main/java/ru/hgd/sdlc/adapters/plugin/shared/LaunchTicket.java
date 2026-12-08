package ru.hgd.sdlc.adapters.plugin.shared;

import java.nio.file.Path;
import java.util.Objects;
import java.util.UUID;

/** Durable identity and paths only. Shell arguments and environment stay with the execution request. */
public record LaunchTicket(UUID instanceId, String workerId, UUID incarnationId, UUID runId, UUID launchId,
                           Path workingDirectory, Path stdoutPath, Path stderrPath) {
    public LaunchTicket {
        Objects.requireNonNull(instanceId, "installation ID");
        Objects.requireNonNull(incarnationId, "worker incarnation");
        Objects.requireNonNull(runId, "Run ID");
        Objects.requireNonNull(launchId, "launch ID");
        if (workerId == null || workerId.isBlank()) {
            throw new IllegalArgumentException("Worker ID is required for a process launch");
        }
        workingDirectory = absolutePath(Objects.requireNonNull(workingDirectory, "working directory"));
        stdoutPath = stdoutPath == null ? null : absolutePath(stdoutPath);
        stderrPath = stderrPath == null ? null : absolutePath(stderrPath);
    }

    private static Path absolutePath(Path path) {
        if (!path.isAbsolute()) {
            throw new IllegalArgumentException("Launch ticket paths must be absolute");
        }
        return path.normalize();
    }
}
