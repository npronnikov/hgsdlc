package ru.hgd.sdlc.adapters.persistence.project;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import java.time.Instant;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
@Transactional
public class ProjectRepositoryImpl implements ProjectRepository {
    private final ProjectJpaRepository repository;
    public ProjectRepositoryImpl(ProjectJpaRepository repository) {
        this.repository = repository;
    }
    @Override
    public List<Project> findAllByOrderByUpdatedAtDesc() {
        return repository.findAllByOrderByUpdatedAtDesc().stream().map(ProjectPersistenceEntity::toDomain).toList();
    }

    @Override
    public List<Project> findByTeamIdOrderByUpdatedAtDesc(UUID teamId) {
        return repository.findByTeamIdOrderByUpdatedAtDesc(teamId).stream().map(ProjectPersistenceEntity::toDomain).toList();
    }
    @Override
    public List<Project> findAllById(Iterable<UUID> projectIds) {
        return repository.findAllById(projectIds).stream().map(ProjectPersistenceEntity::toDomain).toList();
    }
    @Override
    public List<Project> findByLastRunIdIn(Collection<UUID> runIds) {
        return repository.findByLastRunIdIn(runIds).stream().map(ProjectPersistenceEntity::toDomain).toList();
    }

    @Override
    public Optional<Project> findById(UUID projectId) {
        return repository.findById(projectId).map(ProjectPersistenceEntity::toDomain);
    }

    @Override
    public Optional<Project> lockById(UUID projectId) {
        return repository.lockById(projectId).map(ProjectPersistenceEntity::toDomain);
    }

    @Override
    public Optional<Project> findByIdAndTeamId(UUID projectId, UUID teamId) {
        return repository.findByIdAndTeamId(projectId, teamId).map(ProjectPersistenceEntity::toDomain);
    }
    @Override
    public Project save(Project project) {
        return saveAndFlush(project);
    }

    @Override
    public Project saveAndFlush(Project project) {
        return repository.saveAndFlush(ProjectPersistenceEntity.fromDomain(project)).toDomain();
    }

    @Override
    public List<Project> saveAll(List<Project> projects) {
        return repository.saveAllAndFlush(projects.stream().map(ProjectPersistenceEntity::fromDomain).toList())
                .stream().map(ProjectPersistenceEntity::toDomain).toList();
    }

    @Override
    public int clearScmProviderId(UUID scmProviderId) {
        return repository.clearScmProviderId(scmProviderId);
    }

    @Override
    public void clearLastRunReferences(Collection<UUID> runIds, Instant now) {
        for (ProjectPersistenceEntity project : repository.findByLastRunIdIn(runIds)) {
            project.setLastRunId(null);
            project.setUpdatedAt(now);
        }
        // Managed changes flush in the same purge transaction before its Run deletion commits.
    }

    @Override
    public boolean setOutboundWebhooksEnabled(UUID projectId, boolean enabled) {
        ProjectPersistenceEntity project = repository.findById(projectId)
                .orElseThrow(() -> new NotFoundException("Project not found: " + projectId));
        if (project.isOutboundWebhooksEnabled() != enabled) {
            project.setOutboundWebhooksEnabled(enabled);
            project.setUpdatedAt(Instant.now());
        }
        return enabled;
    }
}
