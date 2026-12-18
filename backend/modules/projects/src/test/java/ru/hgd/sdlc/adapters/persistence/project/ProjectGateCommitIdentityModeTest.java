package ru.hgd.sdlc.adapters.persistence.project;

import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.GateCommitIdentityMode;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ProjectGateCommitIdentityModeTest {
    @Test
    void newProjectsDefaultToTechnicalMode() {
        assertEquals(GateCommitIdentityMode.TECHNICAL, new Project().getGateCommitIdentityMode());
        assertEquals(GateCommitIdentityMode.TECHNICAL, Project.builder().build().getGateCommitIdentityMode());
    }

    @Test
    void persistenceDefaultsMissingModeForLegacyBuilders() {
        Project project = Project.builder().gateCommitIdentityMode(null).build();

        var persistence = ProjectPersistenceEntity.fromDomain(project);
        persistence.ensureDefaults();

        assertEquals(GateCommitIdentityMode.TECHNICAL, persistence.toDomain().getGateCommitIdentityMode());
    }
}
