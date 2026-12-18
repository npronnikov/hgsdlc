package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.benchmark.BenchmarkGatePolicy.Candidate;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;

/** Supplies only the execution facts the evaluation gate policy needs. */
public final class BenchmarkGateContext {
    private BenchmarkGateContext() {}

    public static Candidate fromRun(RunEntity run) {
        return run == null ? null : new Candidate(run.getId(), run.getLaunchSource() == RunLaunchSource.BENCHMARK);
    }
}
