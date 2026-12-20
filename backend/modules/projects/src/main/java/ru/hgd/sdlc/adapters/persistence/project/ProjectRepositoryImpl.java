package ru.hgd.sdlc.adapters.persistence.project;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.project.event.ProjectTeamChanged;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import java.time.Instant;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
@Transactional
public class ProjectRepositoryImpl implements ProjectRepository {
    private final ProjectJpaRepository repository;
    private final ApplicationEventPublisher events;

    public ProjectRepositoryImpl(ProjectJpaRepository repository, ApplicationEventPublisher events) {
        this.repository = repository;
        this.events = events;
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
        UUID previous = repository.findById(project.getId()).map(ProjectPersistenceEntity::getTeamId).orElse(null);
        Project saved = repository.saveAndFlush(ProjectPersistenceEntity.fromDomain(project)).toDomain();
        publishTeamChange(previous, saved);
        return saved;
    }

    @Override
    public List<Project> saveAll(List<Project> projects) {
        Map<UUID, UUID> teams = new HashMap<>();
        repository.findAllById(projects.stream().map(Project::getId).toList())
                .forEach(project -> teams.put(project.getId(), project.getTeamId()));
        List<Project> saved = repository.saveAllAndFlush(projects.stream().map(ProjectPersistenceEntity::fromDomain).toList())
                .stream().map(ProjectPersistenceEntity::toDomain).toList();
        saved.forEach(project -> publishTeamChange(teams.get(project.getId()), project));
        return saved;
    }

    private void publishTeamChange(UUID previous, Project project) {
        if (previous != null && !Objects.equals(previous, project.getTeamId())) {
            events.publishEvent(new ProjectTeamChanged(project.getId()));
        }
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
