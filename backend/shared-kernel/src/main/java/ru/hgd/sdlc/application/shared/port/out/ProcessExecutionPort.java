package ru.hgd.sdlc.application.shared.port.out;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface ProcessExecutionPort {
    ProcessExecutionResult execute(ProcessExecutionRequest request) throws IOException;

    enum Purpose { UNCLASSIFIED, SERVICE, PROJECT, AGENT }

    record Sandbox(Purpose purpose, Path workspace, Path state, List<Path> readOnlyRoots, boolean run) {
        public Sandbox {
            readOnlyRoots = List.copyOf(readOnlyRoots);
            if (purpose == null || (purpose == Purpose.PROJECT || purpose == Purpose.AGENT) != (workspace != null)
                    || (purpose == Purpose.AGENT && state == null) || (workspace == null && state != null)
                    || (!readOnlyRoots.isEmpty() && (purpose != Purpose.AGENT || run || readOnlyRoots.size() != 2))
                    || (run && workspace == null)) {
                throw new IllegalArgumentException("Invalid sandbox permissions");
            }
        }

        public static Sandbox project(Path workspace) {
            return new Sandbox(Purpose.PROJECT, workspace, null, List.of(), true);
        }

        public static Sandbox agent(Path workspace, Path state, List<Path> roots, boolean run) {
            return new Sandbox(Purpose.AGENT, workspace, state, roots, run);
        }

        public static Sandbox service() {
            return new Sandbox(Purpose.SERVICE, null, null, List.of(), false);
        }
    }

    record ProcessExecutionRequest(
            UUID runId,
            List<String> command,
            Path workingDirectory,
            Map<String, String> environment,
            int timeoutSeconds,
            Path stdoutPath,
            Path stderrPath,
            boolean cancelOnRunCancellation,
            long stdoutReadLimitBytes,
            Sandbox sandbox
    ) {
        public ProcessExecutionRequest(UUID runId, List<String> command, Path workingDirectory,
                Map<String, String> environment, int timeoutSeconds, Path stdoutPath, Path stderrPath,
                boolean cancelOnRunCancellation, long stdoutReadLimitBytes) {
            this(runId, command, workingDirectory, environment, timeoutSeconds, stdoutPath, stderrPath,
                    cancelOnRunCancellation, stdoutReadLimitBytes,
                    new Sandbox(Purpose.UNCLASSIFIED, null, null, List.of(), false));
        }

        public ProcessExecutionRequest withSandbox(Sandbox permissions) {
            return new ProcessExecutionRequest(runId, command, workingDirectory, environment, timeoutSeconds,
                    stdoutPath, stderrPath, cancelOnRunCancellation, stdoutReadLimitBytes, permissions);
        }

        public ProcessExecutionRequest {
            java.util.Objects.requireNonNull(sandbox);
            environment = environment == null ? Map.of() : Map.copyOf(environment);
        }

        public ProcessExecutionRequest(
                UUID runId,
                List<String> command,
                Path workingDirectory,
                Map<String, String> environment,
                int timeoutSeconds,
                Path stdoutPath,
                Path stderrPath,
                boolean cancelOnRunCancellation
        ) {
            this(runId, command, workingDirectory, environment, timeoutSeconds, stdoutPath, stderrPath,
                    cancelOnRunCancellation, 0L);
        }

        public ProcessExecutionRequest(
                UUID runId,
                List<String> command,
                Path workingDirectory,
                int timeoutSeconds,
                Path stdoutPath,
                Path stderrPath,
                boolean cancelOnRunCancellation
        ) {
            this(runId, command, workingDirectory, Map.of(), timeoutSeconds, stdoutPath, stderrPath,
                    cancelOnRunCancellation);
        }

        public ProcessExecutionRequest(
                UUID runId,
                List<String> command,
                Path workingDirectory,
                int timeoutSeconds,
                Path stdoutPath,
                Path stderrPath,
                boolean cancelOnRunCancellation,
                long stdoutReadLimitBytes
        ) {
            this(runId, command, workingDirectory, Map.of(), timeoutSeconds, stdoutPath, stderrPath,
                    cancelOnRunCancellation, stdoutReadLimitBytes);
        }
    }

    record ProcessExecutionResult(
            int exitCode,
            String stdout,
            String stderr,
            String stdoutPath,
            String stderrPath
    ) {}

    class ProcessCancelledException extends IOException {
        public ProcessCancelledException(String message) {
            super(message);
        }
    }
}
