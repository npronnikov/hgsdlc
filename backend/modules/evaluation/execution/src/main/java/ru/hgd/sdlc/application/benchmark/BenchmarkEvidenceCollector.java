package ru.hgd.sdlc.application.benchmark;

import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceRepository.Claim;

import java.io.IOException;

/** Collect and publish evidence using the registered owner's workspace and live claim. */
public interface BenchmarkEvidenceCollector {
    void collect(Claim claim, Runnable requireCurrent) throws IOException;
}
