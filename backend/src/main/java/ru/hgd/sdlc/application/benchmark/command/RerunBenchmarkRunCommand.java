package ru.hgd.sdlc.application.benchmark.command;

import java.util.UUID;

public record RerunBenchmarkRunCommand(
        UUID sourceRunId,
        String instructionOverride,
        UUID projectIdOverride,
        String codingAgent,
        UUID artifactVersionIdOverride,
        UUID artifactVersionIdBOverride,
        String actor
) {
}
