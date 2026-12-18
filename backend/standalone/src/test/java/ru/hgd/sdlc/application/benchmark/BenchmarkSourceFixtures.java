package ru.hgd.sdlc.application.benchmark;

import ru.hgd.sdlc.application.execution.port.in.BenchmarkSourceRuns.Source;
import ru.hgd.sdlc.domain.execution.RunEntity;

public final class BenchmarkSourceFixtures {
    private BenchmarkSourceFixtures() {}

    public static Source snapshot(RunEntity run) {
        return new Source(run.getId(), run.getProjectId(), run.getFeatureRequest(), run.getFinishedAt(),
                run.getFlowCanonicalName(), run.getStatus(), run.isDebugMode(), run.getLaunchSource(),
                run.getClearedAt(), run.getResourceVersion(), run.isBenchmarkProtected(), run.getFlowSnapshotJson(),
                run.getLaunchParamsJson(), run.getTargetBranch(), run.getWorkspaceRoot(), run.getCurrentNodeId(),
                run.getWorkBranch());
    }
}
