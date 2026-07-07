package ru.hgd.sdlc.application.project;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.project.command.ArchiveProjectCommand;
import ru.hgd.sdlc.application.project.command.CreateProjectCommand;
import ru.hgd.sdlc.application.project.command.DeleteProjectCommand;
import ru.hgd.sdlc.application.project.command.UpdateProjectCommand;
import ru.hgd.sdlc.application.project.command.UpdateProjectRulesCommand;
import ru.hgd.sdlc.application.project.port.in.ProjectCommandUseCase;
import ru.hgd.sdlc.application.project.port.in.ProjectQueryUseCase;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.project.query.GetProjectQuery;
import ru.hgd.sdlc.application.project.query.ListProjectsQuery;
import ru.hgd.sdlc.application.project.result.ProjectResult;
import ru.hgd.sdlc.application.project.result.ProjectSummaryResult;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectRulesMaterializationPolicy;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class ProjectService implements ProjectQueryUseCase, ProjectCommandUseCase {
    private static final String DEFAULT_BRANCH = "main";

    private final ProjectRepository repository;

    public ProjectService(ProjectRepository repository) {
        this.repository = repository;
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
        return toResult(repository.saveAndFlush(project));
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
        }
        if (command.teamId() != null && !command.teamId().equals(project.getTeamId())) {
            project.setTeamId(command.teamId());
            updated = true;
        }
        if (!updated) {
            throw new ValidationException("No fields to update");
        }
        project.setUpdatedAt(Instant.now());
        return toResult(repository.saveAndFlush(project));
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
                project.getResourceVersion()
        );
    }

    private ProjectResult toResult(Project project) {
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
                project.getResourceVersion()
        );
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
