package ru.hgd.sdlc.application.benchmark;

import java.util.UUID;

public record BenchmarkJudgeConfiguration(UUID id, String model, String instruction, String skillsJson,
        String subagentsJson, String schema, String schemaHash, UUID benchmarkRunId, String catalogSnapshotJson) {
    public BenchmarkJudgeConfiguration(UUID id, String model, String instruction, String skillsJson,
            String subagentsJson, String schema, String schemaHash) {
        this(id, model, instruction, skillsJson, subagentsJson, schema, schemaHash, null, null);
    }
}
