package ru.hgd.sdlc.application.benchmark;

import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudgeRepository.Attempt;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudgeRepository.Claim;
import ru.hgd.sdlc.application.execution.port.in.BenchmarkSourceRuns.Source;

import java.io.IOException;
import java.nio.file.Path;

/** Physical evidence verification and Final Judge execution in the registered owner workspace. */
public interface BenchmarkJudgeOperations {
    record Verified(Path judgeRoot, Path sourceRoot, Path candidateRoot, Source candidate) {}

    Verified verifyEvidence(Claim claim, Runnable requireCurrent) throws IOException;

    BenchmarkJudgeResult execute(Claim claim, Attempt attempt, Verified verified, Runnable requireCurrent);
}
