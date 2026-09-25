package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RevisitWorkspaceServiceTest {

    @TempDir
    Path tempDir;

    private ExecutionNodeExecutionRepository nodeExecutionRepository;
    private RunWorkspacePaths runWorkspacePaths;
    private RunRepositoryWorkspaceService runRepositoryWorkspaceService;
    private RevisitWorkspaceService service;
    private RunEntity run;

    @BeforeEach
    void setUp() {
        nodeExecutionRepository = mock(ExecutionNodeExecutionRepository.class);
        runWorkspacePaths = mock(RunWorkspacePaths.class);
        runRepositoryWorkspaceService = mock(RunRepositoryWorkspaceService.class);
        service = new RevisitWorkspaceService(
                nodeExecutionRepository,
                mock(RunGitCommandRunner.class),
                runWorkspacePaths,
                new JsonPayloads(new ObjectMapper()),
                mock(AuditTxService.class),
                runRepositoryWorkspaceService
        );
        run = RunEntity.builder().id(UUID.randomUUID()).build();
        when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(tempDir);
        when(runWorkspacePaths.resolveRunScopeRoot(tempDir)).thenReturn(tempDir);
        // пустой список репо: git-операции роллбека не выполняются, тестируем только гвард вида ноды
        when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of());
    }

    private NodeExecutionEntity failedExecution(String nodeKind) {
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(run.getId())
                .nodeId("node-1")
                .nodeKind(nodeKind)
                .attemptNo(1)
                .status(NodeExecutionStatus.FAILED)
                .preAttemptSha("abc123")
                .checkpointRef("refs/checkpoints/run-node")
                .build();
        when(nodeExecutionRepository.findById(execution.getId())).thenReturn(java.util.Optional.of(execution));
        when(nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(run.getId())).thenReturn(List.of(execution));
        return execution;
    }

    @Test
    void commandExecutionPassesKindGuardAndRollsBack() {
        NodeExecutionEntity execution = failedExecution("command");

        RevisitWorkspaceService.RevisitWorkspaceResult result =
                service.rollbackFailedExecution(run, execution.getId());

        assertEquals("abc123", result.preAttemptSha());
        assertEquals("refs/checkpoints/run-node", result.checkpointRef());
        Mockito.verify(runRepositoryWorkspaceService).repositoriesForRun(run);
    }

    @Test
    void aiExecutionStillPassesKindGuard() {
        NodeExecutionEntity execution = failedExecution("ai");

        RevisitWorkspaceService.RevisitWorkspaceResult result =
                service.rollbackFailedExecution(run, execution.getId());

        assertEquals("abc123", result.preAttemptSha());
    }

    @Test
    void humanNodeKindIsRejected() {
        NodeExecutionEntity execution = failedExecution("human_approval");

        ValidationException ex = assertThrows(ValidationException.class,
                () -> service.rollbackFailedExecution(run, execution.getId()));

        assertEquals("Manual retry rollback requires AI or command execution", ex.getMessage());
        Mockito.verifyNoInteractions(runRepositoryWorkspaceService);
    }
}
