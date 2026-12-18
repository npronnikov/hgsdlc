package ru.hgd.sdlc.application.project.port.out;

import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;

import java.util.List;
import java.util.UUID;

/** Integration policy validating repository hosts against the selected SCM provider. */
public interface ProjectScmRepositoryValidation {
    void validate(UUID scmProviderId, List<ProjectRepositoryEntity> repositories);
}
