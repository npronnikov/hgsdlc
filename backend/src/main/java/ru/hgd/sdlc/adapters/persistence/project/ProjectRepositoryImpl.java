package ru.hgd.sdlc.adapters.persistence.project;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.domain.project.Project;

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
    public List<Project> findAllById(Iterable<UUID> projectIds) {
        return repository.findAllById(projectIds);
    }
    @Override
    public Optional<Project> findById(UUID projectId) {
        return repository.findById(projectId);
    }
    @Override
    public Optional<Project> findFirstByRepoUrl(String repoUrl) {
        return repository.findFirstByRepoUrl(repoUrl);
    }
    @Override
    public Project save(Project project) {
        return repository.save(project);
    }
}
