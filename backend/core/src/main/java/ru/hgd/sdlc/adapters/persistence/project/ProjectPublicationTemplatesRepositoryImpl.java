package ru.hgd.sdlc.adapters.persistence.project;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.project.port.out.ProjectPublicationTemplatesRepository;
import ru.hgd.sdlc.domain.project.ProjectPublicationTemplates;

import java.util.Optional;
import java.util.UUID;

@Transactional
public class ProjectPublicationTemplatesRepositoryImpl implements ProjectPublicationTemplatesRepository {
    private final ProjectPublicationTemplatesJpaRepository repository;

    public ProjectPublicationTemplatesRepositoryImpl(ProjectPublicationTemplatesJpaRepository repository) {
        this.repository = repository;
    }

    @Override
    public Optional<ProjectPublicationTemplates> findByProjectId(UUID projectId) {
        return repository.findById(projectId);
    }

    @Override
    public ProjectPublicationTemplates save(ProjectPublicationTemplates templates) {
        return repository.save(templates);
    }

    @Override
    public void deleteByProjectId(UUID projectId) {
        // deleteById уже no-op для отсутствующей строки: идемпотентный сброс не требует проверки существования
        repository.deleteById(projectId);
    }
}
