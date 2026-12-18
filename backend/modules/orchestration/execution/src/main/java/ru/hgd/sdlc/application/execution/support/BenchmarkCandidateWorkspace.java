package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;

import java.util.Map;

/** Completes checkout through the Worker execution owner using its current durable Run. */
public class BenchmarkCandidateWorkspace {
    private final ExecutionRunRepository runs;
    private final RunWorkspaceBootstrap workspace;

    public BenchmarkCandidateWorkspace(ExecutionRunRepository runs, RunWorkspaceBootstrap workspace) {
        this.runs = runs;
        this.workspace = workspace;
    }

    public RunWorkspaceManifest complete(RunWork work, Map<String, String> baseShas) {
        var run = runs.findById(work.runId()).orElseThrow(() ->
                new RunWorkerUnavailableException("Benchmark candidate Run is no longer available"));
        return workspace.completeBenchmarkWorkspace(work, run, baseShas);
    }
}
