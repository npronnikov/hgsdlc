package ru.hgd.sdlc.adapters.persistence.project;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.project.port.out.ProjectLaunchProfileRepository;
import ru.hgd.sdlc.domain.project.ProjectLaunchProfileEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public class ProjectLaunchProfileRepositoryImpl implements ProjectLaunchProfileRepository {

    private final ProjectLaunchProfileJpaRepository repository;

    public ProjectLaunchProfileRepositoryImpl(ProjectLaunchProfileJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public ProjectLaunchProfileEntity save(ProjectLaunchProfileEntity entity) {
        // flush на месте: конфликты уникальности/версии должны всплывать внутри
        // try/catch вызывающего, а не на commit (иначе классификация недостижима)
        return repository.saveAndFlush(entity);
    }

    @Override
    public Optional<ProjectLaunchProfileEntity> findByIdAndProjectId(UUID id, UUID projectId) {
        return repository.findByIdAndProjectId(id, projectId);
    }

    @Override
    public Optional<ProjectLaunchProfileEntity> findByProjectIdAndName(UUID projectId, String name) {
        return repository.findByProjectIdAndName(projectId, name);
    }

    @Override
    public List<ProjectLaunchProfileEntity> findByProjectIdOrderByNameAsc(UUID projectId) {
        return repository.findByProjectIdOrderByNameAsc(projectId);
    }

    @Override
    public List<ProjectLaunchProfileEntity> findByProjectIdIn(List<UUID> projectIds) {
        return repository.findByProjectIdIn(projectIds);
    }

    @Override
    public void deleteById(UUID id) {
        repository.deleteById(id);
    }
}
