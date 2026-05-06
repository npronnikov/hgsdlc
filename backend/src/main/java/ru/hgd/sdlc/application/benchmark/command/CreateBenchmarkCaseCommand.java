package ru.hgd.sdlc.application.benchmark.command;

import java.util.UUID;

public record CreateBenchmarkCaseCommand(
        String instruction,
        UUID projectId,
        String name,
        String artifactType,
        String artifactId,
        String artifactTypeB,
        String artifactIdB,
        String createdBy
) {
}
