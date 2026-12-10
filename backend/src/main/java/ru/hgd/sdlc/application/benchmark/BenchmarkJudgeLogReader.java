package ru.hgd.sdlc.application.benchmark;

import java.util.UUID;

public interface BenchmarkJudgeLogReader {
    BenchmarkJudgeLogService.LogChunk readLog(String workerId, UUID benchmarkId, UUID caseId, UUID evaluationId,
                                               String source, long offset, String authorization);
}
