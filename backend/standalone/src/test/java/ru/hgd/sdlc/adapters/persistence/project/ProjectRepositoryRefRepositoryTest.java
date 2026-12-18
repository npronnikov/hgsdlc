package ru.hgd.sdlc.adapters.persistence.project;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class ProjectRepositoryRefRepositoryTest {
    @Autowired
    private ProjectRepositoryRefRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        jdbcTemplate.execute("DELETE FROM project_repositories");
    }

    @Test
    void projectRepositoriesAreReturnedInAliasOrder() {
        UUID projectId = UUID.randomUUID();
        saveProjectRepository(projectId, "frontend");
        saveProjectRepository(projectId, "main");

        List<ProjectRepositoryEntity> result = repository.findByProjectIdOrderByAliasAsc(projectId);

        Assertions.assertEquals(List.of("frontend", "main"), result.stream().map(ProjectRepositoryEntity::getAlias).toList());
    }

    private void saveProjectRepository(UUID projectId, String alias) {
        Instant now = Instant.now();
        repository.saveAll(List.of(ProjectRepositoryEntity.builder()
                .id(UUID.randomUUID())
                .projectId(projectId)
                .alias(alias)
                .repoUrl("https://example.com/" + alias + ".git")
                .defaultBranch("main")
                .createdAt(now)
                .updatedAt(now)
                .build()));
    }
}
