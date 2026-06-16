package ru.hgd.sdlc.adapters.rest.project;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.project.command.ArchiveProjectCommand;
import ru.hgd.sdlc.application.project.command.CreateProjectCommand;
import ru.hgd.sdlc.application.project.command.DeleteProjectCommand;
import ru.hgd.sdlc.application.project.command.UpdateProjectCommand;
import ru.hgd.sdlc.application.project.query.GetProjectAutonomyQuery;
import ru.hgd.sdlc.application.project.query.GetProjectQuery;
import ru.hgd.sdlc.application.project.query.ListProjectsQuery;
import ru.hgd.sdlc.application.project.result.ProjectAutonomyResult;
import ru.hgd.sdlc.application.project.result.ProjectResult;
import ru.hgd.sdlc.application.project.result.ProjectSummaryResult;

import java.util.UUID;

@Component
public class ProjectRestMapper {
    public ListProjectsQuery toListProjectsQuery() {
        return new ListProjectsQuery();
    }

    public GetProjectQuery toGetProjectQuery(UUID projectId) {
        return new GetProjectQuery(projectId);
    }

    public GetProjectAutonomyQuery toGetProjectAutonomyQuery(UUID projectId, String periodKey) {
        return new GetProjectAutonomyQuery(projectId, periodKey);
    }

    public CreateProjectCommand toCreateProjectCommand(ProjectCreateRequest request) {
        if (request == null) {
            return null;
        }
        return new CreateProjectCommand(request.name(), request.description(), request.repoUrl(), request.defaultBranch());
    }

    public UpdateProjectCommand toUpdateProjectCommand(UUID projectId, ProjectUpdateRequest request) {
        if (request == null) {
            return null;
        }
        return new UpdateProjectCommand(
                projectId,
                request.name(),
                request.description(),
                request.repoUrl(),
                request.defaultBranch(),
                request.resourceVersion()
        );
    }

    public ArchiveProjectCommand toArchiveProjectCommand(UUID projectId) {
        return new ArchiveProjectCommand(projectId);
    }

    public DeleteProjectCommand toDeleteProjectCommand(UUID projectId) {
        return new DeleteProjectCommand(projectId);
    }

    public ProjectResponse toProjectResponse(ProjectResult result) {
        return new ProjectResponse(
                result.id(),
                result.name(),
                result.description(),
                result.repoUrl(),
                result.defaultBranch(),
                result.status().name().toLowerCase(),
                result.lastRunId(),
                result.createdAt(),
                result.updatedAt(),
                result.resourceVersion()
        );
    }

    public ProjectSummaryResponse toProjectSummaryResponse(ProjectSummaryResult result) {
        return new ProjectSummaryResponse(
                result.id(),
                result.name(),
                result.description(),
                result.repoUrl(),
                result.defaultBranch(),
                result.status().name().toLowerCase(),
                result.lastRunId(),
                result.updatedAt(),
                result.resourceVersion()
        );
    }

    public ProjectController.ProjectAutonomyResponse toProjectAutonomyResponse(ProjectAutonomyResult result) {
        return new ProjectController.ProjectAutonomyResponse(
                result.projectId(),
                new ProjectController.AutonomyPeriodResponse(
                        result.period().key(),
                        result.period().label(),
                        result.period().timezone(),
                        result.period().bucketMode(),
                        result.period().currentFrom(),
                        result.period().currentTo(),
                        result.period().previousFrom(),
                        result.period().previousTo()
                ),
                new ProjectController.AutonomySummaryResponse(
                        result.summary().successfulRunsCurrent(),
                        result.summary().successfulRunsPrevious(),
                        result.summary().deltaSuccessfulRuns(),
                        result.summary().successfulRunsWithGatesBypassedCurrent(),
                        result.summary().successfulRunsWithGatesBypassedPrevious(),
                        result.summary().deltaSuccessfulRunsWithGatesBypassed(),
                        result.summary().weightedStructuralAutonomyIndexPct(),
                        result.summary().deltaWeightedStructuralAutonomyIndexPp(),
                        result.summary().avgInputGateInstancesPerSuccessfulRun(),
                        result.summary().deltaAvgInputGateInstancesPerSuccessfulRun(),
                        result.summary().avgApprovalGateInstancesPerSuccessfulRun(),
                        result.summary().deltaAvgApprovalGateInstancesPerSuccessfulRun(),
                        result.summary().avgInputGateWaitMinutesPerSuccessfulRun(),
                        result.summary().deltaAvgInputGateWaitMinutesPerSuccessfulRun(),
                        result.summary().avgApprovalGateWaitMinutesPerSuccessfulRun(),
                        result.summary().deltaAvgApprovalGateWaitMinutesPerSuccessfulRun(),
                        result.summary().inputGateWaitMinutesTotal(),
                        result.summary().approvalGateWaitMinutesTotal(),
                        result.summary().reworkRequestedCount(),
                        result.summary().deltaReworkRequestedCount()
                ),
                result.flows().stream()
                        .map((flow) -> new ProjectController.AutonomyFlowRowResponse(
                                flow.flowCanonicalName(),
                                flow.rowStatus(),
                                flow.successfulRunsCurrent(),
                                flow.successfulRunsPrevious(),
                                flow.deltaSuccessfulRuns(),
                                new ProjectController.AutonomyStructuralResponse(
                                        flow.structural().nodesAvg(),
                                        flow.structural().inputGatesAvg(),
                                        flow.structural().approvalGatesAvg(),
                                        flow.structural().autonomyIndexPctAvg(),
                                        flow.structural().deltaAutonomyIndexPp()
                                ),
                                new ProjectController.AutonomyActualResponse(
                                        flow.actual().avgInputGateInstancesPerSuccessfulRun(),
                                        flow.actual().deltaAvgInputGateInstancesPerSuccessfulRun(),
                                        flow.actual().avgApprovalGateInstancesPerSuccessfulRun(),
                                        flow.actual().deltaAvgApprovalGateInstancesPerSuccessfulRun()
                                ),
                                new ProjectController.AutonomyWaitTimeResponse(
                                        flow.waitTime().inputGateWaitMinutesTotal(),
                                        flow.waitTime().approvalGateWaitMinutesTotal(),
                                        flow.waitTime().avgInputGateWaitMinutesPerSuccessfulRun(),
                                        flow.waitTime().deltaAvgInputGateWaitMinutesPerSuccessfulRun(),
                                        flow.waitTime().avgApprovalGateWaitMinutesPerSuccessfulRun(),
                                        flow.waitTime().deltaAvgApprovalGateWaitMinutesPerSuccessfulRun()
                                ),
                                new ProjectController.AutonomyReworkResponse(
                                        flow.rework().reworkRequestedCount(),
                                        flow.rework().deltaReworkRequestedCount()
                                )
                        ))
                        .toList()
        );
    }
}
