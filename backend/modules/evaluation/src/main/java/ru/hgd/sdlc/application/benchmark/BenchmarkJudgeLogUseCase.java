package ru.hgd.sdlc.application.benchmark;

import java.util.UUID;

/** Judge-log read for callers that have already authorized the benchmark scope. */
public interface BenchmarkJudgeLogUseCase {
    BenchmarkJudgeLogChunk read(UUID runId, UUID caseId, UUID evaluationId, String source, long offset);
}
