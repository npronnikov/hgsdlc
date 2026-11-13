package ru.hgd.sdlc.adapters.persistence.project;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.project.Project;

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
        return repository.findAllByOrderByUpdatedAtDesc();
    }

    @Override
    public List<Project> findByTeamIdOrderByUpdatedAtDesc(UUID teamId) {
        return repository.findByTeamIdOrderByUpdatedAtDesc(teamId);
    }
    @Override
    public List<Project> findAllById(Iterable<UUID> projectIds) {
        return repository.findAllById(projectIds);
    }
    @Override
    public List<Project> findByLastRunIdIn(Collection<UUID> runIds) {
        return repository.findByLastRunIdIn(runIds);
    }

    @Override
    public Optional<Project> findById(UUID projectId) {
        return repository.findById(projectId);
    }

    @Override
    public Optional<Project> lockById(UUID projectId) {
        return repository.lockById(projectId);
    }

    @Override
    public Optional<Project> findByIdAndTeamId(UUID projectId, UUID teamId) {
        return repository.findByIdAndTeamId(projectId, teamId);
    }
    @Override
    public Project save(Project project) {
        return repository.save(project);
    }

    @Override
    public Project saveAndFlush(Project project) {
        return repository.saveAndFlush(project);
    }

    @Override
    public List<Project> saveAll(List<Project> projects) {
        return repository.saveAll(projects);
    }

    @Override
    public int clearScmProviderId(UUID scmProviderId) {
        return repository.clearScmProviderId(scmProviderId);
    }
}
