package ru.hgd.sdlc.adapters.persistence.execution;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
class RunRepositoryRepositoryTest {
    @Autowired
    private RunRepositoryRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        jdbcTemplate.execute("DELETE FROM run_repositories");
    }

    @Test
    void firstBaseHeadIsRetainedIndependentlyForEachAlias() {
        UUID runId = UUID.randomUUID();
        saveRunRepository(runId, "web", 0);
        saveRunRepository(runId, "api", 1);

        repository.recordBaseHeadSha(runId, "web", "abc123");
        repository.recordBaseHeadSha(runId, "api", "def456");
        repository.recordBaseHeadSha(runId, "web", "changed");
        repository.recordBaseHeadSha(runId, "api", "changed");

        Assertions.assertEquals(List.of("abc123", "def456"),
                repository.findByRunIdOrderBySelectionOrderAscAliasAsc(runId).stream()
                        .map(RunRepositoryEntity::getBaseHeadSha).toList());
    }

    @Test
    void runRepositoriesAreReturnedInSelectionOrder() {
        UUID runId = UUID.randomUUID();
        saveRunRepository(runId, "api", 1);
        saveRunRepository(runId, "web", 0);

        List<RunRepositoryEntity> loaded = repository.findByRunIdOrderBySelectionOrderAscAliasAsc(runId);

        Assertions.assertEquals(List.of("web", "api"), loaded.stream().map(RunRepositoryEntity::getAlias).toList());
    }

    private RunRepositoryEntity saveRunRepository(UUID runId, String alias, int selectionOrder) {
        Instant now = Instant.now();
        RunRepositoryEntity repo = RunRepositoryEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .alias(alias)
                .repoUrl("https://example.com/" + alias + ".git")
                .targetBranch("main")
                .workBranch("run/test")
                .selectionOrder(selectionOrder)
                .createdAt(now)
                .updatedAt(now)
                .build();
        return repository.saveAll(List.of(repo)).getFirst();
    }
}
