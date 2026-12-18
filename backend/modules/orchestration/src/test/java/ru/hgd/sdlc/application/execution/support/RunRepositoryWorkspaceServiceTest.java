package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.fail;

class RunRepositoryWorkspaceServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void repositoriesForRunRequiresPersistedRunRepositories() {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(UUID.randomUUID())
                .workspaceRoot("/tmp/run")
                .build();
        RunRepositoryRepository runRepositoryRepository = Mockito.mock(RunRepositoryRepository.class);
        Mockito.when(runRepositoryRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(runId)).thenReturn(List.of());

        RunRepositoryWorkspaceService service = new RunRepositoryWorkspaceService(
                runRepositoryRepository,
                () -> fail("A stored run root should take precedence")
        );

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> service.repositoriesForRun(run)
        );
        Assertions.assertTrue(ex.getMessage().contains("Run repositories are missing"));
    }

    @Test
    void primaryRepositoryRootFollowsActualAliasInsteadOfMainSlug() {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(UUID.randomUUID())
                .workspaceRoot("/tmp/run")
                .build();
        RunRepositoryRepository runRepositoryRepository = Mockito.mock(RunRepositoryRepository.class);
        Mockito.when(runRepositoryRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(runId))
                .thenReturn(List.of(runRepository(runId, "fixture-repo")));

        RunRepositoryWorkspaceService service = new RunRepositoryWorkspaceService(
                runRepositoryRepository,
                () -> fail("A stored run root should take precedence")
        );

        Assertions.assertEquals(Path.of("/tmp/run/fixture-repo"), service.primaryRepositoryRoot(run));
    }

    @Test
    void primaryRepositoryRootFallsBackToMainSlugWithoutRunRepositories() {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(UUID.randomUUID())
                .workspaceRoot("/tmp/run")
                .build();
        RunRepositoryRepository runRepositoryRepository = Mockito.mock(RunRepositoryRepository.class);
        Mockito.when(runRepositoryRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(runId)).thenReturn(List.of());

        RunRepositoryWorkspaceService service = new RunRepositoryWorkspaceService(
                runRepositoryRepository,
                () -> fail("A stored run root should take precedence")
        );

        Assertions.assertEquals(Path.of("/tmp/run/main"), service.primaryRepositoryRoot(run));
    }

    @Test
    void repositoryRootUsesAliasEvenWhenRunRootHasOldGitDirectory() throws Exception {
        UUID runId = UUID.randomUUID();
        Path runRoot = tempDir.resolve("run");
        RunEntity run = RunEntity.builder().id(runId).projectId(UUID.randomUUID())
                .workspaceRoot(runRoot.toString()).build();
        Files.createDirectories(runRoot.resolve(".git"));
        RunRepositoryRepository repositories = Mockito.mock(RunRepositoryRepository.class);
        Mockito.when(repositories.findByRunIdOrderBySelectionOrderAscAliasAsc(runId))
                .thenReturn(List.of(runRepository(runId, "main")));

        RunRepositoryWorkspaceService service = new RunRepositoryWorkspaceService(repositories, () -> fail("A stored run root should take precedence"));

        Assertions.assertEquals(runRoot.resolve("main"), service.repositoriesForRun(run).getFirst().root());
        Assertions.assertEquals(runRoot.resolve("main"), service.primaryRepositoryRoot(run));
    }

    private RunRepositoryEntity runRepository(UUID runId, String alias) {
        return RunRepositoryEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .alias(alias)
                .repoUrl("file://localhost/tmp/fixture.git")
                .targetBranch("main")
                .selectionOrder(0)
                .build();
    }
}
