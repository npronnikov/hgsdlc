package ru.hgd.sdlc.adapters.persistence.execution;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@Import(RuntimeIntegrationTestConfig.class)
class RunRepositoryRepositoryTest extends RuntimeIntegrationTestBase {
    @Autowired
    private RunRepositoryRepository repository;

    @BeforeEach
    void setUp() {
        resetRuntimeData();
    }

    @Test
    void firstBaseHeadIsRetainedIndependentlyForEachAlias() {
        UUID runId = createOwnedRun();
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
        UUID runId = createOwnedRun();
        saveRunRepository(runId, "api", 1);
        saveRunRepository(runId, "web", 0);

        List<RunRepositoryEntity> loaded = repository.findByRunIdOrderBySelectionOrderAscAliasAsc(runId);

        Assertions.assertEquals(List.of("web", "api"), loaded.stream().map(RunRepositoryEntity::getAlias).toList());
    }

    private UUID createOwnedRun() {
        var project = createProject(initGitRemoteRepoOnce().toUri().toString());
        return persistOwnedRunFixture(RunEntity.builder().id(UUID.randomUUID()).projectId(project.getId())
                .targetBranch("main").flowCanonicalName("repository-fixture@1").flowSnapshotJson("{}")
                .currentNodeId("start").featureRequest("persisted repository query").status(RunStatus.CREATED)
                .createdBy("test").createdAt(Instant.now()).build()).getId();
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
