package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunGitCommandRunner;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

class RevisitWorkspaceServiceTest {

    @Test
    void legacyReworkAndRetryReuseBaseCheckpointAcrossRepositories() throws Exception {
        ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        RunGitCommandRunner gitCommandRunner = Mockito.mock(RunGitCommandRunner.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        AuditTxService auditTxService = Mockito.mock(AuditTxService.class);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        RevisitWorkspaceService service = new RevisitWorkspaceService(
                nodeExecutionRepository,
                gitCommandRunner,
                runWorkspacePaths,
                new JsonPayloads(new ObjectMapper()),
                auditTxService,
                runRepositoryWorkspaceService
        );

        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .workspaceRoot("/tmp/run")
                .workBranch("codex/test")
                .build();
        NodeExecutionEntity first = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(run.getId())
                .nodeId("draft")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.SUCCEEDED)
                .preAttemptSha("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
                .checkpointRef("refs/hgdlc/checkpoints/" + run.getId() + "/draft/main/base")
                .startedAt(Instant.parse("2026-07-11T11:00:00Z"))
                .build();
        NodeExecutionEntity target = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(run.getId())
                .nodeId("draft")
                .nodeKind("ai")
                .attemptNo(2)
                .status(NodeExecutionStatus.SUCCEEDED)
                .preAttemptSha("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")
                .checkpointRef("refs/hgdlc/checkpoints/" + run.getId() + "/draft/main/base")
                .startedAt(Instant.parse("2026-07-11T12:00:00Z"))
                .build();
        RunRepositoryWorkspace main = repository(run, "main");
        RunRepositoryWorkspace frontend = repository(run, "frontend");

        Mockito.when(nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), "draft"))
                .thenReturn(Optional.of(target));
        Mockito.when(nodeExecutionRepository.findByRunIdOrderByStartedAtAsc(run.getId()))
                .thenReturn(List.of(first, target));
        Mockito.when(nodeExecutionRepository.findById(target.getId())).thenReturn(Optional.of(target));
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/tmp/run"));
        Mockito.when(runWorkspacePaths.resolveRunScopeRoot(Path.of("/tmp/run"))).thenReturn(Path.of("/tmp/run/.hgsdlc"));
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(main, frontend));
        Mockito.when(gitCommandRunner.runGitCommand(
                        Mockito.eq(run.getId()), Mockito.anyList(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenAnswer(invocation -> {
                    List<String> command = invocation.getArgument(1);
                    if (command.contains("rev-parse") && command.contains("--abbrev-ref")) {
                        return new CommandResult(0, "codex/test\n", "", "stdout", "stderr");
                    }
                    return new CommandResult(0, "", "", "stdout", "stderr");
                });

        RevisitWorkspaceService.RevisitWorkspaceResult result = service.apply(
                run, target.getId(), "draft", false);

        org.junit.jupiter.api.Assertions.assertEquals(target.getPreAttemptSha(), result.preAttemptSha());
        org.junit.jupiter.api.Assertions.assertEquals(first.getCheckpointRef(), result.checkpointRef());
        target.setStatus(NodeExecutionStatus.FAILED);
        RevisitWorkspaceService.RevisitWorkspaceResult retry = service.rollbackFailedExecution(run, target.getId());
        org.junit.jupiter.api.Assertions.assertEquals(first.getPreAttemptSha(), retry.preAttemptSha());
        org.junit.jupiter.api.Assertions.assertEquals(first.getCheckpointRef(), retry.checkpointRef());
        Mockito.verify(auditTxService, Mockito.times(2)).appendAudit(
                Mockito.eq(run.getId()),
                Mockito.eq(target.getId()),
                Mockito.isNull(),
                Mockito.eq("revisit_workspace_restored"),
                Mockito.eq(ActorType.SYSTEM),
                Mockito.eq("runtime"),
                Mockito.argThat(payload -> ((List<?>) ((java.util.Map<?, ?>) payload).get("repositories")).size() == 2)
        );
        Mockito.verify(gitCommandRunner, Mockito.atLeastOnce()).runGitCommand(
                Mockito.eq(run.getId()), Mockito.anyList(), Mockito.eq(main.root()), Mockito.any(), Mockito.any());
        Mockito.verify(gitCommandRunner, Mockito.atLeastOnce()).runGitCommand(
                Mockito.eq(run.getId()), Mockito.anyList(), Mockito.eq(frontend.root()), Mockito.any(), Mockito.any());
        Mockito.verify(gitCommandRunner, Mockito.times(2)).runGitCommand(
                Mockito.eq(run.getId()), Mockito.eq(List.of("git", "checkout", first.getPreAttemptSha(), "--", ".")),
                Mockito.eq(main.root()), Mockito.any(), Mockito.any());
        Mockito.verify(gitCommandRunner, Mockito.times(2)).runGitCommand(
                Mockito.eq(run.getId()), Mockito.eq(List.of("git", "checkout",
                        "refs/hgdlc/checkpoints/" + run.getId() + "/draft/frontend/base", "--", ".")),
                Mockito.eq(frontend.root()), Mockito.any(), Mockito.any());
    }

    private RunRepositoryWorkspace repository(RunEntity run, String alias) {
        return new RunRepositoryWorkspace(
                run.getId(),
                alias,
                Path.of("/tmp/run").resolve(alias),
                "https://example.com/" + alias + ".git",
                "main",
                "codex/test",
                null
        );
    }
}
