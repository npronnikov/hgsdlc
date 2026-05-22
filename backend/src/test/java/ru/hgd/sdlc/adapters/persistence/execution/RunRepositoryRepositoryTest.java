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
    void runRepositoryBaseHeadCanBeRecordedOnce() {
        RunRepositoryEntity repo = saveRunRepository("main");
        repository.recordBaseHeadSha(repo.getRunId(), "main", "abc123");
        repository.recordBaseHeadSha(repo.getRunId(), "main", "def456");

        RunRepositoryEntity loaded = repository.findByRunIdAndAlias(repo.getRunId(), "main").orElseThrow();
        Assertions.assertEquals("abc123", loaded.getBaseHeadSha());
    }

    @Test
    void runRepositoriesAreReturnedInSelectionOrder() {
        UUID runId = UUID.randomUUID();
        saveRunRepository(runId, "api", 1);
        saveRunRepository(runId, "web", 0);

        List<RunRepositoryEntity> loaded = repository.findByRunIdOrderBySelectionOrderAscAliasAsc(runId);

        Assertions.assertEquals(List.of("web", "api"), loaded.stream().map(RunRepositoryEntity::getAlias).toList());
    }

    private RunRepositoryEntity saveRunRepository(String alias) {
        return saveRunRepository(UUID.randomUUID(), alias, 0);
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
