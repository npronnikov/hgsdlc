package ru.hgd.sdlc.application.execution.service;

import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.in.BenchmarkSourceRuns;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public class BenchmarkSourceRunsService implements BenchmarkSourceRuns {
    private final ExecutionRunRepository runs;
    private final RunRepositoryRepository runRepositories;

    public BenchmarkSourceRunsService(ExecutionRunRepository runs, RunRepositoryRepository runRepositories) {
        this.runs = runs;
        this.runRepositories = runRepositories;
    }

    @Override
    public Optional<Source> find(UUID runId) {
        return runs.findById(runId).map(BenchmarkSourceRunsService::source);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Source> findForUpdate(UUID runId) {
        return runs.findByIdForUpdate(runId).map(BenchmarkSourceRunsService::source);
    }

    @Override
    public List<Source> listForProject(UUID projectId) {
        return runs.findByProjectIdOrderByCreatedAtDesc(projectId).stream()
                .map(BenchmarkSourceRunsService::source).toList();
    }

    @Override
    public List<Repository> repositories(UUID runId) {
        return runRepositories.findByRunIdOrderBySelectionOrderAscAliasAsc(runId).stream()
                .map(row -> new Repository(row.getAlias(), row.getTargetBranch(), row.getBaseHeadSha())).toList();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void protect(UUID runId) {
        RunEntity run = runs.findByIdForUpdate(runId)
                .orElseThrow(() -> new NotFoundException("Source Run not found: " + runId));
        if (!run.isBenchmarkProtected()) {
            run.setBenchmarkProtected(true);
            runs.save(run);
            runs.flush();
        }
    }

    private static Source source(RunEntity run) {
        return new Source(run.getId(), run.getProjectId(), run.getFeatureRequest(), run.getFinishedAt(),
                run.getFlowCanonicalName(), run.getStatus(), run.isDebugMode(), run.getLaunchSource(),
                run.getClearedAt(), run.getResourceVersion(), run.isBenchmarkProtected(), run.getFlowSnapshotJson(),
                run.getLaunchParamsJson(), run.getTargetBranch(), run.getWorkspaceRoot(), run.getCurrentNodeId(), run.getWorkBranch());
    }
}
