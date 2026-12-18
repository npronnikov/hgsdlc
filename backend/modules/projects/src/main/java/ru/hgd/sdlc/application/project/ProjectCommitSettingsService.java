package ru.hgd.sdlc.application.project;

import jakarta.persistence.OptimisticLockException;
import java.time.Instant;
import java.util.UUID;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.project.GateCommitIdentityMode;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

@Service
public class ProjectCommitSettingsService {
    private final ProjectRepository repository;

    public ProjectCommitSettingsService(ProjectRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public Result get(UUID projectId) {
        return toResult(findProject(projectId));
    }

    @Transactional
    public Result update(UUID projectId, GateCommitIdentityMode mode, Long resourceVersion) {
        if (mode == null) {
            throw new ValidationException("gate_commit_identity_mode is required");
        }
        if (resourceVersion == null) {
            throw new ValidationException("resource_version is required");
        }
        Project project = findProject(projectId);
        if (project.getResourceVersion() != resourceVersion) {
            throw new ConflictException("resource_version mismatch");
        }
        project.setGateCommitIdentityMode(mode);
        project.setUpdatedAt(Instant.now());
        try {
            return toResult(repository.saveAndFlush(project));
        } catch (OptimisticLockingFailureException | OptimisticLockException ex) {
            throw new ConflictException("resource_version mismatch");
        }
    }

    private Project findProject(UUID projectId) {
        return repository.findById(projectId)
                .orElseThrow(() -> new NotFoundException("Project not found: " + projectId));
    }

    private Result toResult(Project project) {
        return new Result(project.getGateCommitIdentityMode(), project.getResourceVersion());
    }

    public record Result(GateCommitIdentityMode mode, long resourceVersion) {
    }
}
