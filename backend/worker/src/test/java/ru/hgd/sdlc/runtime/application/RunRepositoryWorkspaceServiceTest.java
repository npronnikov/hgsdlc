package ru.hgd.sdlc.runtime.application;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

class RunRepositoryWorkspaceServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void repositoriesForRunRequiresPersistedRunRepositories() {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(UUID.randomUUID())
                .build();
        RunRepositoryRepository runRepositoryRepository = Mockito.mock(RunRepositoryRepository.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/tmp/run"));
        Mockito.when(runRepositoryRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(runId)).thenReturn(List.of());

        RunRepositoryWorkspaceService service = new RunRepositoryWorkspaceService(
                runRepositoryRepository,
                runWorkspacePaths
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
                .build();
        RunRepositoryRepository runRepositoryRepository = Mockito.mock(RunRepositoryRepository.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/tmp/run"));
        Mockito.when(runRepositoryRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(runId))
                .thenReturn(List.of(runRepository(runId, "fixture-repo")));

        RunRepositoryWorkspaceService service = new RunRepositoryWorkspaceService(
                runRepositoryRepository,
                runWorkspacePaths
        );

        Assertions.assertEquals(Path.of("/tmp/run/fixture-repo"), service.primaryRepositoryRoot(run));
    }

    @Test
    void primaryRepositoryRootFallsBackToMainSlugWithoutRunRepositories() {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(UUID.randomUUID())
                .build();
        RunRepositoryRepository runRepositoryRepository = Mockito.mock(RunRepositoryRepository.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/tmp/run"));
        Mockito.when(runWorkspacePaths.resolvePrimaryRepositoryRoot(run)).thenReturn(Path.of("/tmp/run/main"));
        Mockito.when(runRepositoryRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(runId)).thenReturn(List.of());

        RunRepositoryWorkspaceService service = new RunRepositoryWorkspaceService(
                runRepositoryRepository,
                runWorkspacePaths
        );

        Assertions.assertEquals(Path.of("/tmp/run/main"), service.primaryRepositoryRoot(run));
    }

    @Test
    void repositoryRootUsesAliasEvenWhenRunRootHasOldGitDirectory() throws Exception {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).projectId(UUID.randomUUID()).build();
        Path runRoot = tempDir.resolve("run");
        Files.createDirectories(runRoot.resolve(".git"));
        RunRepositoryRepository repositories = Mockito.mock(RunRepositoryRepository.class);
        RunWorkspacePaths paths = Mockito.mock(RunWorkspacePaths.class);
        Mockito.when(paths.resolveRunWorkspaceRoot(run)).thenReturn(runRoot);
        Mockito.when(repositories.findByRunIdOrderBySelectionOrderAscAliasAsc(runId))
                .thenReturn(List.of(runRepository(runId, "main")));

        RunRepositoryWorkspaceService service = new RunRepositoryWorkspaceService(repositories, paths);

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
