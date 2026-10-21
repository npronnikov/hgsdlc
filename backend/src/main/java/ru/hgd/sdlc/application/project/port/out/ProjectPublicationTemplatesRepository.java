package ru.hgd.sdlc.application.project.port.out;

import ru.hgd.sdlc.domain.project.ProjectPublicationTemplates;

import java.util.Optional;
import java.util.UUID;

public interface ProjectPublicationTemplatesRepository {
    Optional<ProjectPublicationTemplates> findByProjectId(UUID projectId);

    ProjectPublicationTemplates save(ProjectPublicationTemplates templates);

    void deleteByProjectId(UUID projectId);
}
