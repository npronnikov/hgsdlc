package ru.hgd.sdlc.application.project;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.project.command.ArchiveProjectCommand;
import ru.hgd.sdlc.application.project.command.CreateProjectCommand;
import ru.hgd.sdlc.application.project.command.DeleteProjectCommand;
import ru.hgd.sdlc.application.project.command.ProjectRepositoryCommand;
import ru.hgd.sdlc.application.project.command.UpdateProjectCommand;
import ru.hgd.sdlc.application.project.command.UpdateProjectRulesCommand;
import ru.hgd.sdlc.application.project.port.in.ProjectCommandUseCase;
import ru.hgd.sdlc.application.project.port.in.ProjectQueryUseCase;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.application.project.query.GetProjectQuery;
import ru.hgd.sdlc.application.project.query.ListProjectsQuery;
import ru.hgd.sdlc.application.project.result.ProjectRepositoryResult;
import ru.hgd.sdlc.application.project.result.ProjectResult;
import ru.hgd.sdlc.application.project.result.ProjectSummaryResult;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.project.RepositoryAlias;
import ru.hgd.sdlc.domain.project.ProjectRulesMaterializationPolicy;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

@Service
public class ProjectService implements ProjectQueryUseCase, ProjectCommandUseCase {
    private static final String DEFAULT_BRANCH = "main";

    private final ProjectRepository repository;
    private final ProjectRepositoryRefRepository repositoryRefs;

    public ProjectService(ProjectRepository repository, ProjectRepositoryRefRepository repositoryRefs) {
        this.repository = repository;
        this.repositoryRefs = repositoryRefs;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ProjectSummaryResult> list(ListProjectsQuery query) {
        return repository.findAllByOrderByUpdatedAtDesc().stream()
                .map(this::toSummaryResult)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public ProjectResult get(GetProjectQuery query) {
        UUID projectId = query == null ? null : query.projectId();
        if (projectId == null) {
            throw new ValidationException("project_id is required");
        }
        return toResult(findProject(projectId));
    }

    @Override
    @Transactional
    public ProjectResult create(CreateProjectCommand command) {
        if (command == null) {
            throw new ValidationException("Request body is required");
        }
        String name = normalize(command.name());
        String repoUrl = normalize(command.repoUrl());
        String description = normalize(command.description());
        if (name == null) {
            throw new ValidationException("name is required");
        }
        if (repoUrl == null) {
            throw new ValidationException("repo_url is required");
        }
        String defaultBranch = normalize(command.defaultBranch());
        if (defaultBranch == null) {
            defaultBranch = DEFAULT_BRANCH;
        }

        Instant now = Instant.now();
        Project project = new Project();
        project.setId(UUID.randomUUID());
        project.setName(name);
        project.setDescription(description);
        project.setRepoUrl(repoUrl);
        project.setDefaultBranch(defaultBranch);
        project.setTeamId(command.teamId());
        project.setRulesMarkdown(null);
        project.setRulesMaterializationPolicy(ProjectRulesMaterializationPolicy.REPO_DEFINED);
        project.setStatus(ProjectStatus.ACTIVE);
        project.setCreatedAt(now);
        project.setUpdatedAt(now);

        List<ProjectRepositoryEntity> repositories = normalizeRepositoriesForCreate(project, command, now);
        ProjectRepositoryEntity primary = primaryRepository(repositories);
        project.setRepoUrl(primary.getRepoUrl());
        project.setDefaultBranch(primary.getDefaultBranch());

        Project saved = repository.saveAndFlush(project);
        List<ProjectRepositoryEntity> savedRepositories = repositoryRefs.saveAll(repositories);
        return toResult(saved, savedRepositories);
    }

    @Override
    @Transactional
    public ProjectResult update(UpdateProjectCommand command) {
        if (command == null) {
            throw new ValidationException("Request body is required");
        }
        UUID projectId = command.projectId();
        if (projectId == null) {
            throw new ValidationException("project_id is required");
        }
        if (command.resourceVersion() == null) {
            throw new ValidationException("resource_version is required");
        }

        Project project = findProject(projectId);
        if (project.getResourceVersion() != command.resourceVersion()) {
            throw new ConflictException("resource_version mismatch");
        }

        boolean updated = false;
        boolean mainRepositoryMirrorUpdated = false;
        if (command.name() != null) {
            String name = normalize(command.name());
            if (name == null) {
                throw new ValidationException("name must not be blank");
            }
            project.setName(name);
            updated = true;
        }
        if (command.repoUrl() != null) {
            String repoUrl = normalize(command.repoUrl());
            if (repoUrl == null) {
                throw new ValidationException("repo_url must not be blank");
            }
            project.setRepoUrl(repoUrl);
            updated = true;
            mainRepositoryMirrorUpdated = true;
        }
        if (command.description() != null) {
            project.setDescription(normalize(command.description()));
            updated = true;
        }
        if (command.defaultBranch() != null) {
            String branch = normalize(command.defaultBranch());
            if (branch == null) {
                throw new ValidationException("default_branch must not be blank");
            }
            project.setDefaultBranch(branch);
            updated = true;
            mainRepositoryMirrorUpdated = true;
        }
        if (command.teamId() != null && !command.teamId().equals(project.getTeamId())) {
            project.setTeamId(command.teamId());
            updated = true;
        }
        List<ProjectRepositoryEntity> savedRepositories = null;
        if (command.repositories() != null) {
            Instant now = Instant.now();
            List<ProjectRepositoryEntity> repositories = normalizeRepositoriesForUpdate(
                    project.getId(),
                    command.repositories(),
                    now
            );
            ProjectRepositoryEntity primary = primaryRepository(repositories);
            project.setRepoUrl(primary.getRepoUrl());
            project.setDefaultBranch(primary.getDefaultBranch());
            syncRemovedRepositories(project.getId(), repositories);
            savedRepositories = repositoryRefs.saveAll(repositories);
            updated = true;
        } else if (mainRepositoryMirrorUpdated) {
            savedRepositories = repositoryRefs.saveAll(List.of(syncMainRepositoryMirror(project, Instant.now())));
        }
        if (!updated) {
            throw new ValidationException("No fields to update");
        }
        project.setUpdatedAt(Instant.now());
        Project saved = repository.saveAndFlush(project);
        return savedRepositories == null ? toResult(saved) : toResult(saved, savedRepositories);
    }

    @Override
    @Transactional
    public ProjectResult archive(ArchiveProjectCommand command) {
        UUID projectId = command == null ? null : command.projectId();
        if (projectId == null) {
            throw new ValidationException("project_id is required");
        }
        Project project = findProject(projectId);
        if (project.getStatus() != ProjectStatus.ARCHIVED) {
            project.setStatus(ProjectStatus.ARCHIVED);
            project.setUpdatedAt(Instant.now());
        }
        return toResult(repository.saveAndFlush(project));
    }

    @Override
    @Transactional
    public void delete(DeleteProjectCommand command) {
        UUID projectId = command == null ? null : command.projectId();
        if (projectId == null) {
            throw new ValidationException("project_id is required");
        }
        archive(new ArchiveProjectCommand(projectId));
    }

    @Override
    @Transactional
    public ProjectResult updateRules(UpdateProjectRulesCommand command) {
        if (command == null) {
            throw new ValidationException("Request body is required");
        }
        UUID projectId = command.projectId();
        if (projectId == null) {
            throw new ValidationException("project_id is required");
        }
        if (command.resourceVersion() == null) {
            throw new ValidationException("resource_version is required");
        }

        Project project = findProject(projectId);
        if (project.getResourceVersion() != command.resourceVersion()) {
            throw new ConflictException("resource_version mismatch");
        }

        String normalizedRulesMarkdown = normalizeMultiline(command.rulesMarkdown());
        ProjectRulesMaterializationPolicy policy = ProjectRulesMaterializationPolicy.from(command.rulesMaterializationPolicy());
        project.setRulesMarkdown(normalizedRulesMarkdown);
        project.setRulesMaterializationPolicy(policy);
        project.setUpdatedAt(Instant.now());
        return toResult(repository.saveAndFlush(project));
    }

    private Project findProject(UUID projectId) {
        return repository.findById(projectId)
                .orElseThrow(() -> new NotFoundException("Project not found: " + projectId));
    }

    private ProjectSummaryResult toSummaryResult(Project project) {
        return new ProjectSummaryResult(
                project.getId(),
                project.getName(),
                project.getDescription(),
                project.getRepoUrl(),
                project.getDefaultBranch(),
                project.getTeamId(),
                project.getStatus(),
                project.getLastRunId(),
                project.getUpdatedAt(),
                project.getResourceVersion(),
                toRepositoryResults(repositoryRefs.findByProjectIdOrderByPrimaryDescAliasAsc(project.getId()))
        );
    }

    private ProjectResult toResult(Project project) {
        return toResult(project, repositoryRefs.findByProjectIdOrderByPrimaryDescAliasAsc(project.getId()));
    }

    private ProjectResult toResult(Project project, List<ProjectRepositoryEntity> repositories) {
        return new ProjectResult(
                project.getId(),
                project.getName(),
                project.getDescription(),
                project.getRepoUrl(),
                project.getDefaultBranch(),
                project.getTeamId(),
                project.getRulesMarkdown(),
                project.getRulesMaterializationPolicy(),
                project.getStatus(),
                project.getLastRunId(),
                project.getCreatedAt(),
                project.getUpdatedAt(),
                project.getResourceVersion(),
                toRepositoryResults(repositories)
        );
    }

    private List<ProjectRepositoryEntity> normalizeRepositoriesForCreate(
            Project project,
            CreateProjectCommand command,
            Instant now
    ) {
        List<ProjectRepositoryCommand> requested = command.repositories();
        if (requested == null || requested.isEmpty()) {
            requested = List.of(new ProjectRepositoryCommand(
                    RepositoryAlias.PRIMARY,
                    command.repoUrl(),
                    normalize(command.defaultBranch()) == null ? DEFAULT_BRANCH : normalize(command.defaultBranch())
            ));
        }
        return normalizeRepositoryCommands(project.getId(), requested, Map.of(), now);
    }

    private List<ProjectRepositoryEntity> normalizeRepositoriesForUpdate(
            UUID projectId,
            List<ProjectRepositoryCommand> requested,
            Instant now
    ) {
        Map<String, ProjectRepositoryEntity> existingByAlias = repositoryRefs
                .findByProjectIdOrderByPrimaryDescAliasAsc(projectId)
                .stream()
                .collect(java.util.stream.Collectors.toMap(ProjectRepositoryEntity::getAlias, repo -> repo));
        return normalizeRepositoryCommands(projectId, requested, existingByAlias, now);
    }

    private List<ProjectRepositoryEntity> normalizeRepositoryCommands(
            UUID projectId,
            List<ProjectRepositoryCommand> requested,
            Map<String, ProjectRepositoryEntity> existingByAlias,
            Instant now
    ) {
        if (requested == null || requested.isEmpty()) {
            throw new ValidationException("project repositories must include alias main");
        }

        Map<String, ProjectRepositoryEntity> byAlias = new LinkedHashMap<>();
        for (ProjectRepositoryCommand command : requested) {
            if (command == null) {
                continue;
            }
            String alias = RepositoryAlias.requireValid(command.alias());
            if (byAlias.containsKey(alias)) {
                throw new ValidationException("duplicate repository alias: " + alias);
            }
            String repoUrl = normalize(command.repoUrl());
            if (repoUrl == null) {
                throw new ValidationException("repository repo_url is required for alias " + alias);
            }
            String defaultBranch = normalize(command.defaultBranch());
            if (defaultBranch == null) {
                defaultBranch = DEFAULT_BRANCH;
            }

            ProjectRepositoryEntity existing = existingByAlias.get(alias);
            ProjectRepositoryEntity entity = existing == null ? new ProjectRepositoryEntity() : existing;
            if (entity.getId() == null) {
                entity.setId(UUID.randomUUID());
                entity.setCreatedAt(now);
            }
            entity.setProjectId(projectId);
            entity.setAlias(alias);
            entity.setRepoUrl(repoUrl);
            entity.setDefaultBranch(defaultBranch);
            entity.setPrimaryRepo(RepositoryAlias.PRIMARY.equals(alias));
            entity.setUpdatedAt(now);
            byAlias.put(alias, entity);
        }

        if (!byAlias.containsKey(RepositoryAlias.PRIMARY)) {
            throw new ValidationException("project repositories must include alias main");
        }

        return byAlias.values().stream()
                .sorted(repositoryOrder())
                .toList();
    }

    private void syncRemovedRepositories(UUID projectId, List<ProjectRepositoryEntity> repositories) {
        Set<String> requestedAliases = repositories.stream()
                .map(ProjectRepositoryEntity::getAlias)
                .collect(java.util.stream.Collectors.toCollection(TreeSet::new));
        List<String> aliasesToDelete = repositoryRefs.findByProjectIdOrderByPrimaryDescAliasAsc(projectId).stream()
                .map(ProjectRepositoryEntity::getAlias)
                .filter(alias -> !requestedAliases.contains(alias))
                .toList();
        repositoryRefs.deleteByProjectIdAndAliasIn(projectId, aliasesToDelete);
    }

    private ProjectRepositoryEntity syncMainRepositoryMirror(Project project, Instant now) {
        ProjectRepositoryEntity entity = repositoryRefs
                .findByProjectIdAndAlias(project.getId(), RepositoryAlias.PRIMARY)
                .orElseGet(() -> {
                    ProjectRepositoryEntity created = new ProjectRepositoryEntity();
                    created.setId(UUID.randomUUID());
                    created.setProjectId(project.getId());
                    created.setAlias(RepositoryAlias.PRIMARY);
                    created.setCreatedAt(now);
                    return created;
                });
        entity.setRepoUrl(project.getRepoUrl());
        entity.setDefaultBranch(project.getDefaultBranch());
        entity.setPrimaryRepo(true);
        entity.setUpdatedAt(now);
        return entity;
    }

    private ProjectRepositoryEntity primaryRepository(List<ProjectRepositoryEntity> repositories) {
        return repositories.stream()
                .filter(ProjectRepositoryEntity::isPrimaryRepo)
                .findFirst()
                .orElseThrow(() -> new ValidationException("project repositories must include alias main"));
    }

    private List<ProjectRepositoryResult> toRepositoryResults(List<ProjectRepositoryEntity> repositories) {
        if (repositories == null || repositories.isEmpty()) {
            return List.of();
        }
        return repositories.stream()
                .sorted(repositoryOrder())
                .map(repo -> new ProjectRepositoryResult(
                        repo.getId(),
                        repo.getAlias(),
                        repo.getRepoUrl(),
                        repo.getDefaultBranch(),
                        repo.isPrimaryRepo()
                ))
                .toList();
    }

    private Comparator<ProjectRepositoryEntity> repositoryOrder() {
        return Comparator.comparing(ProjectRepositoryEntity::isPrimaryRepo).reversed()
                .thenComparing(ProjectRepositoryEntity::getAlias);
    }

    private String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String normalizeMultiline(String value) {
        if (value == null) {
            return null;
        }
        return value.isBlank() ? null : value;
    }
}
