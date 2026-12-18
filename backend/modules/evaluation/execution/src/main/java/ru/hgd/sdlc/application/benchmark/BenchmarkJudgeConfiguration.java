package ru.hgd.sdlc.application.benchmark;

import java.util.UUID;

public record BenchmarkJudgeConfiguration(UUID id, String model, String instruction, String skillsJson,
        String subagentsJson, String schema, String schemaHash, UUID benchmarkRunId, String catalogSnapshotJson) {
}
