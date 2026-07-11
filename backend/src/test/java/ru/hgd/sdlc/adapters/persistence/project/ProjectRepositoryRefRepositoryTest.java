package ru.hgd.sdlc.adapters.persistence.project;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.project.port.out.ProjectRepositoryRefRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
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
    void projectRepositoriesAreReturnedInPrimaryThenAliasOrder() {
        UUID projectId = UUID.randomUUID();
        saveProjectRepository(projectId, "frontend", false);
        saveProjectRepository(projectId, "main", true);

        List<ProjectRepositoryEntity> result = repository.findByProjectIdOrderByPrimaryDescAliasAsc(projectId);

        Assertions.assertEquals(List.of("main", "frontend"), result.stream().map(ProjectRepositoryEntity::getAlias).toList());
    }

    private void saveProjectRepository(UUID projectId, String alias, boolean primary) {
        Instant now = Instant.now();
        repository.saveAll(List.of(ProjectRepositoryEntity.builder()
                .id(UUID.randomUUID())
                .projectId(projectId)
                .alias(alias)
                .repoUrl("https://example.com/" + alias + ".git")
                .defaultBranch("main")
                .primaryRepo(primary)
                .createdAt(now)
                .updatedAt(now)
                .build()));
    }
}
