package ru.hgd.sdlc.application.benchmark;

import java.util.UUID;

public interface BenchmarkJudgeLogReader {
    BenchmarkJudgeLogChunk readLog(String workerId, UUID benchmarkId, UUID caseId, UUID evaluationId,
            String source, long offset, String authorization);
}
