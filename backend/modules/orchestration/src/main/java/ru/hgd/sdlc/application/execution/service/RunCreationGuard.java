package ru.hgd.sdlc.application.execution.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.exception.RunParallelismConflictException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.project.port.in.ProjectTransactionQueries;
import ru.hgd.sdlc.application.settings.RunParallelismSetting;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.ProjectArchivedException;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import java.util.Locale;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class RunCreationGuard {
    private final ProjectTransactionQueries projects;
    private final ExecutionRunRepository runs;
    private final WorkerSettingQueries settings;

    /** The project lock waits out any still-finishing creation transaction before testing absence. */
    public boolean isRunAbsentAfterCreation(UUID projectId, UUID runId) {
        projects.lockById(projectId).orElseThrow(() -> new NotFoundException("Project not found: " + projectId));
        return runs.findById(runId).isEmpty();
    }

    /** Called inside creation's transaction. Global lock order: project, schedule, adapters by ID. */
    public void check(UUID projectId, String effectiveBranch, boolean debugMode, RunLaunchSource launchSource) {
        var project = projects.lockById(projectId)
                .orElseThrow(() -> new NotFoundException("Project not found: " + projectId));
        if (project.getStatus() != ProjectStatus.ACTIVE) {
            throw new ProjectArchivedException(projectId);
        }
        if (debugMode || RunParallelismSetting.isAllowed(settings)) return;
        runs.findLatestActiveNonBenchmarkNonDebugRunByProjectBranchAndStatuses(
                projectId, effectiveBranch, RunStatus.parallelBlockingStatuses(launchSource)).ifPresent(blocker -> {
            throw new RunParallelismConflictException("Cannot start run for target branch '" + blocker.targetBranch()
                    + "': blocking run " + blocker.id() + " is in status "
                    + blocker.status().name().toLowerCase(Locale.ROOT)
                    + ". Retry publish or cancel the blocking run, then start a new run.");
        });
    }
}
