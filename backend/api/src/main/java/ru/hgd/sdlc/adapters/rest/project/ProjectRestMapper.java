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
import ru.hgd.sdlc.application.project.command.RestoreProjectCommand;
import ru.hgd.sdlc.application.project.command.UpdateProjectCommand;
import ru.hgd.sdlc.application.project.command.UpdateProjectRulesCommand;
import ru.hgd.sdlc.application.project.query.GetProjectQuery;
import ru.hgd.sdlc.application.project.query.ListProjectsQuery;
import ru.hgd.sdlc.application.project.result.ProjectRepositoryResult;
import ru.hgd.sdlc.application.project.result.ProjectResult;
import ru.hgd.sdlc.application.project.result.ProjectSummaryResult;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.team.Team;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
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

    public CreateProjectCommand toCreateProjectCommand(ProjectCreateRequest request) {
        if (request == null) {
            return null;
        }
        if (request.scmProviderId() == null) {
            throw new ValidationException("scm_provider_id is required");
        }
        return new CreateProjectCommand(
                request.name(),
                request.description(),
                request.teamId(),
                request.scmProviderId(),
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
                request.teamId(),
                request.scmProviderId(),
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

    public RestoreProjectCommand toRestoreProjectCommand(UUID projectId) {
        return new RestoreProjectCommand(projectId);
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
                result.teamId(),
                team == null ? null : team.getName(),
                result.scmProviderId(),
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
                result.teamId(),
                team == null ? null : team.getName(),
                result.scmProviderId(),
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
                project.getTeamId(),
                team == null ? null : team.getName(),
                project.getScmProviderId(),
                project.getStatus().name().toLowerCase(),
                project.getLastRunId(),
                project.getCreatedAt(),
                project.getUpdatedAt(),
                project.getResourceVersion(),
                toRepositoryResponses(project)
        );
    }

    /**
     * Список проектов одним пакетом: команды и репозитории читаются по запросу на весь список,
     * а не по два запроса на каждый проект. При тысячах проектов это разница между несколькими
     * запросами и десятками тысяч.
     */
    public List<ProjectSummaryResponse> toProjectSummaryResponses(List<Project> projects) {
        if (projects.isEmpty()) {
            return List.of();
        }
        Map<UUID, String> teamNames = new HashMap<>();
        List<UUID> teamIds = projects.stream().map(Project::getTeamId).filter(Objects::nonNull).distinct().toList();
        if (!teamIds.isEmpty()) {
            for (Team team : teamRepository.findAllById(teamIds)) {
                teamNames.put(team.getId(), team.getName());
            }
        }
        Map<UUID, List<ProjectRepositoryEntity>> repositoriesByProject = repositoryRefs
                .findByProjectIdInOrderByProjectIdAscAliasAsc(projects.stream().map(Project::getId).toList())
                .stream()
                .collect(Collectors.groupingBy(ProjectRepositoryEntity::getProjectId));
        return projects.stream()
                .map(project -> toProjectSummaryResponse(
                        project,
                        teamNames.get(project.getTeamId()),
                        repositoriesByProject.getOrDefault(project.getId(), List.of())))
                .toList();
    }

    private ProjectSummaryResponse toProjectSummaryResponse(
            Project project,
            String teamName,
            List<ProjectRepositoryEntity> repositories
    ) {
        return new ProjectSummaryResponse(
                project.getId(),
                project.getName(),
                project.getDescription(),
                project.getTeamId(),
                teamName,
                project.getScmProviderId(),
                project.getStatus().name().toLowerCase(),
                project.getLastRunId(),
                project.getUpdatedAt(),
                project.getResourceVersion(),
                repositories.stream()
                        .map(repo -> new ProjectRepositoryResponse(
                                repo.getId(),
                                repo.getAlias(),
                                repo.getRepoUrl(),
                                repo.getDefaultBranch()))
                        .toList()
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
        return repositories.stream()
                .map(repo -> new ProjectRepositoryResponse(
                        repo.getId(),
                        repo.getAlias(),
                        repo.getRepoUrl(),
                        repo.getDefaultBranch()
                ))
                .toList();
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
        return responses;
    }

    private List<String> ruleRepositoryAliases(ProjectResult result) {
        return toRuleRepositoryResponses(result).stream()
                .map(ProjectRepositoryResponse::alias)
                .toList();
    }

}
