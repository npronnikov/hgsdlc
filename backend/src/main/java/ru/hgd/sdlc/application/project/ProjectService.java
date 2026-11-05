package ru.hgd.sdlc.application.project;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.beans.factory.annotation.Autowired;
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
import ru.hgd.sdlc.application.shared.validation.GitRefRules;
import ru.hgd.sdlc.application.shared.validation.StorageConstraints;
import ru.hgd.sdlc.application.shared.validation.ViolationCollector;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.project.RepositoryAlias;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.shared.ViolationCodes;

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
    private static final int NAME_MAX = 255;
    private static final int DESCRIPTION_MAX = 2000;
    private static final int REPO_URL_MAX = 512;
    private static final int DEFAULT_BRANCH_MAX = 255;

    private final ProjectRepository repository;
    private final ProjectRepositoryRefRepository repositoryRefs;
    private final ProjectScmProviderValidator scmProviderValidator;
    private final TeamRepository teamRepository;

    public ProjectService(ProjectRepository repository, ProjectRepositoryRefRepository repositoryRefs) {
        this(repository, repositoryRefs, null, null);
    }

    public ProjectService(
            ProjectRepository repository,
            ProjectRepositoryRefRepository repositoryRefs,
            ProjectScmProviderValidator scmProviderValidator
    ) {
        this(repository, repositoryRefs, scmProviderValidator, null);
    }

    @Autowired
    public ProjectService(
            ProjectRepository repository,
            ProjectRepositoryRefRepository repositoryRefs,
            ProjectScmProviderValidator scmProviderValidator,
            TeamRepository teamRepository
    ) {
        this.repository = repository;
        this.repositoryRefs = repositoryRefs;
        this.scmProviderValidator = scmProviderValidator;
        this.teamRepository = teamRepository;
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
        String description = normalize(command.description());
        if (name == null) {
            throw new ValidationException("name is required");
        }
        // V05/V12/V17: лимиты и team reference проверяются до записи (после authorization).
        ViolationCollector storage = new ViolationCollector();
        StorageConstraints.maxLengthBody(storage, "/name", "name", name, NAME_MAX);
        StorageConstraints.noNullCharacterBody(storage, "/name", "name", name);
        StorageConstraints.maxLengthBody(storage, "/description", "description", description, DESCRIPTION_MAX);
        StorageConstraints.noNullCharacterBody(storage, "/description", "description", description);
        requireExistingTeam(storage, command.teamId());
        storage.throwIfAny();

        Instant now = Instant.now();
        UUID projectId = UUID.randomUUID();
        List<ProjectRepositoryEntity> repositories = normalizeRepositoriesForCreate(projectId, command, now);
        validateScmProviderRepositories(command.scmProviderId(), repositories);
        Project project = new Project();
        project.setId(projectId);
        project.setName(name);
        project.setDescription(description);
        project.setTeamId(command.teamId());
        project.setScmProviderId(command.scmProviderId());
        project.setRulesBootstrapMarkdown(null);
        project.setStatus(ProjectStatus.ACTIVE);
        project.setCreatedAt(now);
        project.setUpdatedAt(now);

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
        ViolationCollector storage = new ViolationCollector();
        if (command.name() != null) {
            String name = normalize(command.name());
            if (name == null) {
                throw new ValidationException("name must not be blank");
            }
            StorageConstraints.maxLengthBody(storage, "/name", "name", name, NAME_MAX);
            StorageConstraints.noNullCharacterBody(storage, "/name", "name", name);
            project.setName(name);
            updated = true;
        }
        if (command.description() != null) {
            String description = normalize(command.description());
            StorageConstraints.maxLengthBody(storage, "/description", "description", description, DESCRIPTION_MAX);
            StorageConstraints.noNullCharacterBody(storage, "/description", "description", description);
            project.setDescription(description);
            updated = true;
        }
        if (command.teamId() != null && !command.teamId().equals(project.getTeamId())) {
            requireExistingTeam(storage, command.teamId());
            project.setTeamId(command.teamId());
            updated = true;
        }
        storage.throwIfAny();
        boolean scmProviderUpdated = command.scmProviderId() != null && !command.scmProviderId().equals(project.getScmProviderId());
        UUID effectiveScmProviderId = command.scmProviderId() == null ? project.getScmProviderId() : command.scmProviderId();
        List<ProjectRepositoryEntity> savedRepositories = null;
        if (command.repositories() != null) {
            Instant now = Instant.now();
            List<ProjectRepositoryEntity> repositories = normalizeRepositoriesForUpdate(
                    project.getId(),
                    command.repositories(),
                    now
            );
            validateScmProviderRepositories(effectiveScmProviderId, repositories);
            syncRemovedRepositories(project.getId(), repositories);
            savedRepositories = repositoryRefs.saveAll(repositories);
            updated = true;
        } else if (scmProviderUpdated) {
            validateScmProviderRepositories(
                    effectiveScmProviderId,
                    repositoryRefs.findByProjectIdOrderByAliasAsc(project.getId())
            );
        }
        if (scmProviderUpdated) {
            project.setScmProviderId(command.scmProviderId());
            updated = true;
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
        return archiveProject(projectId);
    }

    // Delete ≡ archive (soft delete by design); the shared body is a private method so the
    // "delete calls archive" path does not read as a proxy-bypassing self-invocation.
    @Override
    @Transactional
    public void delete(DeleteProjectCommand command) {
        UUID projectId = command == null ? null : command.projectId();
        if (projectId == null) {
            throw new ValidationException("project_id is required");
        }
        archiveProject(projectId);
    }

    private ProjectResult archiveProject(UUID projectId) {
        Project project = findProject(projectId);
        if (project.getStatus() != ProjectStatus.ARCHIVED) {
            project.setStatus(ProjectStatus.ARCHIVED);
            project.setUpdatedAt(Instant.now());
        }
        return toResult(repository.saveAndFlush(project));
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

        String normalizedRulesBootstrapMarkdown = normalizeMultiline(command.rulesBootstrapMarkdown());
        project.setRulesBootstrapMarkdown(normalizedRulesBootstrapMarkdown);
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
                project.getTeamId(),
                project.getScmProviderId(),
                project.getStatus(),
                project.getLastRunId(),
                project.getUpdatedAt(),
                project.getResourceVersion(),
                toRepositoryResults(repositoryRefs.findByProjectIdOrderByAliasAsc(project.getId()))
        );
    }

    private ProjectResult toResult(Project project) {
        return toResult(project, repositoryRefs.findByProjectIdOrderByAliasAsc(project.getId()));
    }

    private ProjectResult toResult(Project project, List<ProjectRepositoryEntity> repositories) {
        return new ProjectResult(
                project.getId(),
                project.getName(),
                project.getDescription(),
                project.getTeamId(),
                project.getScmProviderId(),
                project.getRulesBootstrapMarkdown(),
                project.getStatus(),
                project.getLastRunId(),
                project.getCreatedAt(),
                project.getUpdatedAt(),
                project.getResourceVersion(),
                project.getBenchTasksDir(),
                toRepositoryResults(repositories)
        );
    }

    private List<ProjectRepositoryEntity> normalizeRepositoriesForCreate(
            UUID projectId,
            CreateProjectCommand command,
            Instant now
    ) {
        List<ProjectRepositoryCommand> requested = command.repositories();
        if (requested == null || requested.isEmpty()) {
            throw new ValidationException("project repositories must include at least one repository");
        }
        return normalizeRepositoryCommands(projectId, requested, Map.of(), now);
    }

    private List<ProjectRepositoryEntity> normalizeRepositoriesForUpdate(
            UUID projectId,
            List<ProjectRepositoryCommand> requested,
            Instant now
    ) {
        Map<String, ProjectRepositoryEntity> existingByAlias = repositoryRefs
                .findByProjectIdOrderByAliasAsc(projectId)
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
            throw new ValidationException("project repositories must include at least one repository");
        }

        Map<String, ProjectRepositoryEntity> byAlias = new LinkedHashMap<>();
        ViolationCollector storage = new ViolationCollector();
        for (int index = 0; index < requested.size(); index++) {
            ProjectRepositoryCommand command = requested.get(index);
            String itemPath = StorageConstraints.pointer("repositories", String.valueOf(index));
            if (command == null) {
                // V12: null внутри списка — 400 с индексом, а не молчаливый пропуск/NPE.
                storage.add(ValidationViolation.body(ViolationCodes.REQUIRED, itemPath,
                        "repositories[" + index + "] is required"));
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
            StorageConstraints.maxLengthBody(storage, itemPath + "/repo_url", "repo_url", repoUrl, REPO_URL_MAX);
            StorageConstraints.noNullCharacterBody(storage, itemPath + "/repo_url", "repo_url", repoUrl);
            String defaultBranch = normalize(command.defaultBranch());
            if (defaultBranch == null) {
                defaultBranch = DEFAULT_BRANCH;
            }
            StorageConstraints.maxLengthBody(storage, itemPath + "/default_branch", "default_branch",
                    defaultBranch, DEFAULT_BRANCH_MAX);
            StorageConstraints.noNullCharacterBody(storage, itemPath + "/default_branch", "default_branch",
                    defaultBranch);
            GitRefRules.branch(storage, ValidationViolation.Location.BODY,
                    itemPath + "/default_branch", "default_branch", defaultBranch);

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
            entity.setUpdatedAt(now);
            byAlias.put(alias, entity);
        }
        storage.throwIfAny();

        return List.copyOf(byAlias.values());
    }

    /** V05/P01: ссылка на отсутствующую команду отклоняется штатно до FK-ошибки. */
    private void requireExistingTeam(ViolationCollector collector, UUID teamId) {
        if (teamId == null || teamRepository == null) {
            return;
        }
        if (teamRepository.findById(teamId).isEmpty()) {
            collector.add(ValidationViolation.body(ViolationCodes.REFERENCE_NOT_FOUND, "/team_id",
                    "team not found: " + teamId));
        }
    }

    private void syncRemovedRepositories(UUID projectId, List<ProjectRepositoryEntity> repositories) {
        Set<String> requestedAliases = repositories.stream()
                .map(ProjectRepositoryEntity::getAlias)
                .collect(java.util.stream.Collectors.toCollection(TreeSet::new));
        List<String> aliasesToDelete = repositoryRefs.findByProjectIdOrderByAliasAsc(projectId).stream()
                .map(ProjectRepositoryEntity::getAlias)
                .filter(alias -> !requestedAliases.contains(alias))
                .toList();
        repositoryRefs.deleteByProjectIdAndAliasIn(projectId, aliasesToDelete);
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
                        repo.getDefaultBranch()
                ))
                .toList();
    }

    private void validateScmProviderRepositories(UUID scmProviderId, List<ProjectRepositoryEntity> repositories) {
        if (scmProviderValidator != null) {
            scmProviderValidator.validate(scmProviderId, repositories);
        }
    }

    private Comparator<ProjectRepositoryEntity> repositoryOrder() {
        return Comparator.comparing(ProjectRepositoryEntity::getAlias);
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
