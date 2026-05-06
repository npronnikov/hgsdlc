package ru.hgd.sdlc.application.benchmark.command;

import java.util.UUID;

public record StartBenchmarkRunCommand(
        UUID caseId,
        String instructionOverride,
        UUID projectIdOverride,
        String codingAgent,
        UUID artifactVersionIdOverride,
        UUID artifactVersionIdBOverride,
        String createdBy
) {
}
