package ru.hgd.sdlc.application.shared.port.out;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface ProcessExecutionPort {
    ProcessExecutionResult execute(ProcessExecutionRequest request) throws IOException;

    record ProcessExecutionRequest(
            UUID runId,
            List<String> command,
            Path workingDirectory,
            Map<String, String> environment,
            int timeoutSeconds,
            Path stdoutPath,
            Path stderrPath,
            boolean cancelOnRunCancellation
    ) {
        public ProcessExecutionRequest {
            environment = environment == null ? Map.of() : Map.copyOf(environment);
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
            this(runId, command, workingDirectory, Map.of(), timeoutSeconds, stdoutPath, stderrPath, cancelOnRunCancellation);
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
