package ru.hgd.sdlc.bootstrap.notifications;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.project.port.in.ProjectQueries;
import ru.hgd.sdlc.application.project.port.in.ProjectSettingsCommands;
import ru.hgd.sdlc.application.webhook.port.out.NotificationContext;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.Optional;
import java.util.UUID;

/** Composition bridge to existing owner repositories until their public project/Run contracts are extracted. */
@Component
public class NotificationContextAdapter implements NotificationContext {
    private final ExecutionRunRepository runs;
    private final ProjectQueries projects;
    private final ProjectSettingsCommands projectSettings;
    private final RunWorkflowLockService workflow;

    public NotificationContextAdapter(ExecutionRunRepository runs, ProjectQueries projects,
            ProjectSettingsCommands projectSettings, RunWorkflowLockService workflow) {
        this.runs = runs;
        this.projects = projects;
        this.projectSettings = projectSettings;
        this.workflow = workflow;
    }

    @Override public Optional<RunSnapshot> findRun(UUID runId) {
        return runs.findById(runId).map(run -> new RunSnapshot(run.getId(), run.getProjectId(),
                run.getStatus() == null ? null : run.getStatus().name(), run.getFlowCanonicalName(),
                run.getPublishMode() == null ? null : run.getPublishMode().name(), run.getTargetBranch(),
                run.getWorkBranch(), run.getStartedAt(), run.getFinishedAt(), run.getCreatedBy()));
    }

    @Override public Optional<ProjectSettings> findProject(UUID projectId) {
        return projects.findById(projectId).map(this::settings);
    }

    @Override public ProjectSettings updateOutboundEnabled(UUID projectId, boolean enabled) {
        projectSettings.setOutboundWebhooksEnabled(projectId, enabled);
        return findProject(projectId).orElseThrow(() -> new NotFoundException("Project not found: " + projectId));
    }

    @Override public void afterWorkflowUnlock(Runnable action) {
        workflow.afterUnlock(action);
    }

    private ProjectSettings settings(Project project) {
        return new ProjectSettings(project.getId(), project.getName(), project.isOutboundWebhooksEnabled());
    }
}
