package ru.hgd.sdlc.runtime.application;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

class RunRepositoryWorkspaceServiceTest {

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
}
