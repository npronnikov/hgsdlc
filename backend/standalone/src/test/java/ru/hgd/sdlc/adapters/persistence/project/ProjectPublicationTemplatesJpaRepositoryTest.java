package ru.hgd.sdlc.adapters.persistence.project;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectPublicationTemplates;
import ru.hgd.sdlc.domain.project.ProjectStatus;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class ProjectPublicationTemplatesJpaRepositoryTest {
    @Autowired ProjectJpaRepository projects;
    @Autowired ProjectPublicationTemplatesJpaRepository templates;
    @Autowired JdbcTemplate jdbc;

    @Test
    void schemaContainsRequiredSnapshotTemplateColumns() {
        Integer columns = jdbc.queryForObject("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
                WHERE TABLE_NAME = 'PROJECT_PUBLICATION_TEMPLATES'
                  AND COLUMN_NAME = 'TAKEOVER_SNAPSHOT_COMMIT_MESSAGE'
                  AND IS_NULLABLE = 'NO'
                """, Integer.class);
        assertEquals(1, columns);
        assertEquals(1, jdbc.queryForObject("""
                SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
                WHERE TABLE_NAME = 'PROJECT_PUBLICATION_TEMPLATES'
                  AND COLUMN_NAME = 'FAILURE_SNAPSHOT_COMMIT_MESSAGE'
                  AND IS_NULLABLE = 'YES'
                """, Integer.class));
    }

    @Test
    void roundTripsOneCompleteSetAndRetainsItOnArchive() {
        UUID id = createProject();
        Instant created = Instant.now();
        ProjectPublicationTemplates row = ProjectPublicationTemplates.builder()
                .projectId(id).publishCommitMessage("commit").publishPrTitle("title")
                .publishPrBody("body").humanApprovalCommitMessage("approve")
                .takeoverSnapshotCommitMessage("takeover")
                .failureSnapshotCommitMessage("failure")
                .createdAt(created).updatedAt(created).build();
        templates.saveAndFlush(row);
        ProjectPublicationTemplates stored = templates.findById(id).orElseThrow();
        assertEquals("commit", stored.getPublishCommitMessage());
        assertEquals("title", stored.getPublishPrTitle());
        assertEquals("body", stored.getPublishPrBody());
        assertEquals("approve", stored.getHumanApprovalCommitMessage());
        assertEquals("takeover", stored.getTakeoverSnapshotCommitMessage());
        assertEquals("failure", stored.getFailureSnapshotCommitMessage());
        assertEquals(created.toEpochMilli(), stored.getCreatedAt().toEpochMilli());
        assertEquals(0, stored.getResourceVersion());

        stored.setPublishPrBody("new body");
        stored.setUpdatedAt(created.plusSeconds(5));
        templates.saveAndFlush(stored);
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM project_publication_templates WHERE project_id = ?", Integer.class, id));
        assertEquals("new body", templates.findById(id).orElseThrow().getPublishPrBody());
        assertEquals(created.plusSeconds(5).toEpochMilli(), templates.findById(id).orElseThrow().getUpdatedAt().toEpochMilli());
        assertTrue(templates.findById(id).orElseThrow().getResourceVersion() > 0);

        ProjectPersistenceEntity project = projects.findById(id).orElseThrow();
        project.setStatus(ProjectStatus.ARCHIVED);
        projects.saveAndFlush(project);
        assertTrue(templates.existsById(id));
        jdbc.update("DELETE FROM projects WHERE id = ?", id);
        assertFalse(templates.existsById(id));
    }

    private UUID createProject() {
        UUID id = UUID.randomUUID();
        Instant now = Instant.now();
        projects.saveAndFlush(ProjectPersistenceEntity.builder().id(id).name("template test")
                .teamId(Project.DEFAULT_TEAM_ID).status(ProjectStatus.ACTIVE)
                .createdAt(now).updatedAt(now).build());
        return id;
    }
}
