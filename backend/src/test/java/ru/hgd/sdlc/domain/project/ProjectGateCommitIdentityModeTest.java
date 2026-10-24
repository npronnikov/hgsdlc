package ru.hgd.sdlc.domain.project;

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

        project.ensureDefaults();

        assertEquals(GateCommitIdentityMode.TECHNICAL, project.getGateCommitIdentityMode());
    }
}
