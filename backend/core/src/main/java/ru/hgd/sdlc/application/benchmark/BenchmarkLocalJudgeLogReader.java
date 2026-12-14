package ru.hgd.sdlc.application.benchmark;

import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogLookup.Location;

import java.util.UUID;

/** Local judge-log access on the worker or in standalone mode. */
public interface BenchmarkLocalJudgeLogReader {
    BenchmarkJudgeLogChunk readLocal(UUID runId, Location location, String source, long offset);
}
