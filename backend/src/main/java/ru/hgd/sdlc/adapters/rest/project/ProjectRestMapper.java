package ru.hgd.sdlc.adapters.rest.project;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.support.RepositoryRulesBootstrapSection;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.project.command.ArchiveProjectCommand;
import ru.hgd.sdlc.application.project.command.CreateProjectCommand;
import ru.hgd.sdlc.application.project.command.DeleteProjectCommand;
import ru.hgd.sdlc.application.project.command.ProjectRepositoryCommand;
import ru.hgd.sdlc.application.project.command.UpdateProjectCommand;
import ru.hgd.sdlc.application.project.command.UpdateProjectRulesCommand;
import ru.hgd.sdlc.application.project.query.GetProjectAutonomyQuery;
import ru.hgd.sdlc.application.project.query.GetProjectQuery;
import ru.hgd.sdlc.application.project.query.ListProjectsQuery;
import ru.hgd.sdlc.application.project.result.ProjectAutonomyResult;
import ru.hgd.sdlc.application.project.result.ProjectRepositoryResult;
import ru.hgd.sdlc.application.project.result.ProjectResult;
import ru.hgd.sdlc.application.project.result.ProjectSummaryResult;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.team.Team;

import java.util.List;
import java.util.UUID;

@Component
public class ProjectRestMapper {
    private final TeamRepository teamRepository;
    private final ProjectRepositoryRefRepository repositoryRefs;
    private final RepositoryRulesBootstrapSection repositoryRulesBootstrapSection;

    public ProjectRestMapper(
            TeamRepository teamRepository,
            ProjectRepositoryRefRepository repositoryRefs,
            RepositoryRulesBootstrapSection repositoryRulesBootstrapSection
    ) {
        this.teamRepository = teamRepository;
        this.repositoryRefs = repositoryRefs;
        this.repositoryRulesBootstrapSection = repositoryRulesBootstrapSection;
    }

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
        return new CreateProjectCommand(
                request.name(),
                request.description(),
                request.repoUrl(),
                request.defaultBranch(),
                request.teamId(),
                toRepositoryCommands(request.repositories())
        );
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
                request.teamId(),
                request.resourceVersion(),
                toRepositoryCommandsOrNull(request.repositories())
        );
    }

    public UpdateProjectRulesCommand toUpdateProjectRulesCommand(UUID projectId, ProjectRulesUpdateRequest request) {
        if (request == null) {
            return null;
        }
        return new UpdateProjectRulesCommand(
                projectId,
                request.rulesBootstrapMarkdown(),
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
        Team team = result.teamId() == null ? null : teamRepository.findById(result.teamId()).orElse(null);
        return new ProjectResponse(
                result.id(),
                result.name(),
                result.description(),
                result.repoUrl(),
                result.defaultBranch(),
                result.teamId(),
                team == null ? null : team.getName(),
                result.status().name().toLowerCase(),
                result.lastRunId(),
                result.createdAt(),
                result.updatedAt(),
                result.resourceVersion(),
                toRepositoryResponses(result.repositories())
        );
    }

    public ProjectSummaryResponse toProjectSummaryResponse(ProjectSummaryResult result) {
        Team team = result.teamId() == null ? null : teamRepository.findById(result.teamId()).orElse(null);
        return new ProjectSummaryResponse(
                result.id(),
                result.name(),
                result.description(),
                result.repoUrl(),
                result.defaultBranch(),
                result.teamId(),
                team == null ? null : team.getName(),
                result.status().name().toLowerCase(),
                result.lastRunId(),
                result.updatedAt(),
                result.resourceVersion(),
                toRepositoryResponses(result.repositories())
        );
    }

    public ProjectResponse toProjectResponse(Project project) {
        Team team = project.getTeamId() == null ? null : teamRepository.findById(project.getTeamId()).orElse(null);
        return new ProjectResponse(
                project.getId(),
                project.getName(),
                project.getDescription(),
                project.getRepoUrl(),
                project.getDefaultBranch(),
                project.getTeamId(),
                team == null ? null : team.getName(),
                project.getStatus().name().toLowerCase(),
                project.getLastRunId(),
                project.getCreatedAt(),
                project.getUpdatedAt(),
                project.getResourceVersion(),
                toRepositoryResponses(project)
        );
    }

    public ProjectSummaryResponse toProjectSummaryResponse(Project project) {
        Team team = project.getTeamId() == null ? null : teamRepository.findById(project.getTeamId()).orElse(null);
        return new ProjectSummaryResponse(
                project.getId(),
                project.getName(),
                project.getDescription(),
                project.getRepoUrl(),
                project.getDefaultBranch(),
                project.getTeamId(),
                team == null ? null : team.getName(),
                project.getStatus().name().toLowerCase(),
                project.getLastRunId(),
                project.getUpdatedAt(),
                project.getResourceVersion(),
                toRepositoryResponses(project)
        );
    }

    private List<ProjectRepositoryCommand> toRepositoryCommands(List<ProjectRepositoryRequest> repositories) {
        if (repositories == null) {
            return List.of();
        }
        return repositories.stream()
                .map(this::toRepositoryCommand)
                .toList();
    }

    private List<ProjectRepositoryCommand> toRepositoryCommandsOrNull(List<ProjectRepositoryRequest> repositories) {
        if (repositories == null) {
            return null;
        }
        return toRepositoryCommands(repositories);
    }

    private ProjectRepositoryCommand toRepositoryCommand(ProjectRepositoryRequest request) {
        if (request == null) {
            return null;
        }
        return new ProjectRepositoryCommand(request.alias(), request.repoUrl(), request.defaultBranch());
    }

    private List<ProjectRepositoryResponse> toRepositoryResponses(List<ProjectRepositoryResult> repositories) {
        if (repositories == null) {
            return List.of();
        }
        return repositories.stream()
                .map(repo -> new ProjectRepositoryResponse(
                        repo.id(),
                        repo.alias(),
                        repo.repoUrl(),
                        repo.defaultBranch()
                ))
                .toList();
    }

    private List<ProjectRepositoryResponse> toRepositoryResponses(Project project) {
        List<ProjectRepositoryEntity> repositories = repositoryRefs.findByProjectIdOrderByAliasAsc(project.getId());
        if (repositories.isEmpty()) {
            return List.of(toSyntheticMainRepositoryResponse(project));
        }
        return repositories.stream()
                .map(repo -> new ProjectRepositoryResponse(
                        repo.getId(),
                        repo.getAlias(),
                        repo.getRepoUrl(),
                        repo.getDefaultBranch()
                ))
                .toList();
    }

    private ProjectRepositoryResponse toSyntheticMainRepositoryResponse(Project project) {
        return new ProjectRepositoryResponse(
                null,
                "main",
                project.getRepoUrl(),
                project.getDefaultBranch()
        );
    }

    public ProjectRulesResponse toProjectRulesResponse(ProjectResult result) {
        return new ProjectRulesResponse(
                result.id(),
                result.rulesBootstrapMarkdown(),
                projectType(result.repositories()),
                toRuleRepositoryResponses(result),
                repositoryRulesBootstrapSection.render(ruleRepositoryAliases(result)),
                result.resourceVersion()
        );
    }

    public record ProjectRulesResponse(
            @JsonProperty("id") UUID id,
            @JsonProperty("rules_bootstrap_markdown") String rulesBootstrapMarkdown,
            @JsonProperty("project_type") String projectType,
            @JsonProperty("repositories") List<ProjectRepositoryResponse> repositories,
            @JsonProperty("generated_repository_rules_markdown") String generatedRepositoryRulesMarkdown,
            @JsonProperty("resource_version") long resourceVersion
    ) {
    }

    private String projectType(List<ProjectRepositoryResult> repositories) {
        return repositories != null && repositories.size() > 1 ? "MULTIREPO" : "MONOREPO";
    }

    private List<ProjectRepositoryResponse> toRuleRepositoryResponses(ProjectResult result) {
        List<ProjectRepositoryResponse> responses = toRepositoryResponses(result.repositories());
        if (!responses.isEmpty()) {
            return responses;
        }
        return List.of(new ProjectRepositoryResponse(
                null,
                "main",
                result.repoUrl(),
                result.defaultBranch()
        ));
    }

    private List<String> ruleRepositoryAliases(ProjectResult result) {
        return toRuleRepositoryResponses(result).stream()
                .map(ProjectRepositoryResponse::alias)
                .toList();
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
