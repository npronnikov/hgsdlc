package ru.hgd.sdlc.adapters.persistence.project;

import org.springframework.data.jpa.repository.JpaRepository;
import ru.hgd.sdlc.domain.project.ProjectPublicationTemplates;

import java.util.UUID;

public interface ProjectPublicationTemplatesJpaRepository extends JpaRepository<ProjectPublicationTemplates, UUID> {
}
