package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.RunCreationTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.RevisitOrchestrationService;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.GateReworkWorkspacePreparation;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunGitCommandRunner;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest(classes = ru.hgd.sdlc.bootstrap.HgdSdlcApplication.class)
@ActiveProfiles("test")
class PerAttemptRetryIntegrationTest {
    @Autowired ru.hgd.sdlc.application.project.port.out.ProjectRepository projects;
    @TempDir Path tempDir;
    @Autowired RunStateTxService state;
    @Autowired RunCreationTxService creation;
    @Autowired NodeExecutionTxService nodeTx;
    @Autowired ExecutionNodeExecutionRepository persistedExecutions;
    @Autowired ExecutionRunRepository runs;

    @Test
    void manualResetExcludesOnlyFailedAttemptAndRetainsCheckpoint() {
        RunEntity run = newRun("2");
        NodeExecutionEntity first = nodeTx.createNodeExecution(run.getId(), "2", "ai", 1);
        first.setStatus(NodeExecutionStatus.SUCCEEDED);
        persistedExecutions.save(first);
        NodeExecutionEntity failed = nodeTx.createNodeExecution(run.getId(), "2", "ai", 2);
        failed.setStatus(NodeExecutionStatus.FAILED);
        failed.setErrorCode("AGENT_EXECUTION_FAILED");
        failed.setPreAttemptSha("own-sha");
        failed.setCheckpointRef("own-ref");
        persistedExecutions.save(failed);
        run.setStatus(RunStatus.FAILED);
        runs.save(run);

        state.resetRunForManualAiRetry(run.getId(), "2", "tester", 2,
                "AGENT_EXECUTION_FAILED", failed.getId());

        assertTrue(Boolean.TRUE.equals(persistedExecutions.findById(first.getId()).orElseThrow().getCurrentLine()));
        NodeExecutionEntity history = persistedExecutions.findById(failed.getId()).orElseThrow();
        assertFalse(Boolean.TRUE.equals(history.getCurrentLine()));
        assertEquals("own-sha", history.getPreAttemptSha());
        assertEquals("own-ref", history.getCheckpointRef());
        NodeExecutionEntity next = nodeTx.createNodeExecution(run.getId(), "2", "ai", 3);
        assertTrue(Boolean.TRUE.equals(next.getCurrentLine()));
    }

    @Test
    void autoRetryUsesFailedExecutionInsteadOfSuccessfulReworkTarget() {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).checkpointMode("PER_ATTEMPT")
                .currentNodeId("2").status(RunStatus.RUNNING).resourceVersion(1).build();
        RunEntity fresh = RunEntity.builder().id(runId).checkpointMode("PER_ATTEMPT")
                .currentNodeId("2").status(RunStatus.RUNNING).resourceVersion(2).build();
        UUID failedId = UUID.randomUUID();
        RevisitWorkspaceService workspace = mock(RevisitWorkspaceService.class);
        RunStateTxService stateService = mock(RunStateTxService.class);
        AuditTxService auditService = mock(AuditTxService.class);
        RevisitOrchestrationService orchestration = new RevisitOrchestrationService(
                new GateReworkWorkspacePreparation(new ObjectMapper(), workspace), workspace, stateService, auditService, new JsonPayloads(new ObjectMapper()));
        when(stateService.preparePerAttemptRetry(runId, failedId)).thenReturn(fresh);
        when(workspace.rollbackFailedExecution(fresh, failedId)).thenReturn(
                new RevisitWorkspaceService.RevisitWorkspaceResult("failed-sha", "failed-ref", List.of(), List.of()));

        orchestration.retryFailedExecution(run, failedId);

        verify(workspace).rollbackFailedExecution(fresh, failedId);
        verify(stateService).applyPerAttemptRetryTransition(runId, fresh.getResourceVersion(),
                failedId, "failed-sha", "failed-ref");
        verify(auditService).appendAudit(eq(run.getId()), eq(failedId), isNull(),
                eq("workspace_rollback_applied"), any(), eq("runtime"), anyMap());
        verify(workspace, never()).apply(any(), any(), any(), anyBoolean());
    }

    @Test
    void autoTransitionExcludesFailedAttemptButKeepsEarlierSuccessAndRetryBudgetHistory() {
        RunEntity run = newRun("2");
        run = state.markRunStarted(run.getId(), Instant.now());
        NodeExecutionEntity first = nodeTx.createNodeExecution(run.getId(), "2", "ai", 1);
        first.setStatus(NodeExecutionStatus.SUCCEEDED);
        persistedExecutions.save(first);
        NodeExecutionEntity failed = nodeTx.createNodeExecution(run.getId(), "2", "ai", 2);
        failed.setStatus(NodeExecutionStatus.FAILED);
        failed.setErrorCode("AGENT_EXECUTION_FAILED");
        failed.setPreAttemptSha("failed-sha");
        failed.setCheckpointRef("failed-ref");
        persistedExecutions.save(failed);

        state.applyPerAttemptRetryTransition(run.getId(), run.getResourceVersion(), failed.getId(),
                "failed-sha", "failed-ref");

        assertTrue(Boolean.TRUE.equals(persistedExecutions.findById(first.getId()).orElseThrow().getCurrentLine()));
        NodeExecutionEntity history = persistedExecutions.findById(failed.getId()).orElseThrow();
        assertFalse(Boolean.TRUE.equals(history.getCurrentLine()));
        assertEquals(NodeExecutionStatus.FAILED, history.getStatus());
        assertEquals("AGENT_EXECUTION_FAILED", history.getErrorCode());
        assertEquals("failed-sha", history.getPreAttemptSha());
        assertEquals("failed-ref", history.getCheckpointRef());
        assertEquals("2", runs.findById(run.getId()).orElseThrow().getCurrentNodeId());
        UUID runId = run.getId();
        long version = run.getResourceVersion();
        assertThrows(ConflictException.class, () -> state.applyPerAttemptRetryTransition(runId,
                version, failed.getId(), "failed-sha", "failed-ref"));
    }

    @Test
    void retryPreflightUsesCurrentRunVersionAfterSharedSessionUpdate() {
        RunEntity run = newRun("2");
        run = state.markRunStarted(run.getId(), Instant.now());
        long staleVersion = run.getResourceVersion();
        NodeExecutionEntity failed = nodeTx.createNodeExecution(run.getId(), "2", "ai", 1);
        failed.setStatus(NodeExecutionStatus.FAILED);
        failed.setPreAttemptSha("failed-sha");
        failed.setCheckpointRef("failed-ref");
        persistedExecutions.save(failed);
        run.setRunSessionId("shared-session-after-ai");
        runs.save(run);
        RunEntity fresh = state.preparePerAttemptRetry(run.getId(), failed.getId());

        assertTrue(fresh.getResourceVersion() > staleVersion);
        state.applyPerAttemptRetryTransition(run.getId(), fresh.getResourceVersion(), failed.getId(),
                "failed-sha", "failed-ref");
        assertFalse(Boolean.TRUE.equals(persistedExecutions.findById(failed.getId()).orElseThrow().getCurrentLine()));
    }

    @Test
    void failedAttemptRollbackRestoresItsOwnCheckpointAcrossRepositoriesWithoutDeletingHistory() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID firstId = UUID.randomUUID();
        UUID failedId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).checkpointMode("PER_ATTEMPT").workBranch("work").build();
        Path main = tempDir.resolve("main");
        Path other = tempDir.resolve("other");
        String firstMainSha = init(main, "first");
        String firstOtherSha = init(other, "first");
        git(main, "git", "update-ref", ref(runId, "main", firstId), firstMainSha);
        git(other, "git", "update-ref", ref(runId, "other", firstId), firstOtherSha);
        Files.writeString(main.resolve("content.txt"), "second");
        Files.writeString(other.resolve("content.txt"), "second");
        git(main, "git", "add", ".");
        git(other, "git", "add", ".");
        git(main, "git", "commit", "-m", "second");
        git(other, "git", "commit", "-m", "second");
        String failedMainSha = git(main, "git", "rev-parse", "HEAD").trim();
        String failedOtherSha = git(other, "git", "rev-parse", "HEAD").trim();
        git(main, "git", "update-ref", ref(runId, "main", failedId), failedMainSha);
        git(other, "git", "update-ref", ref(runId, "other", failedId), failedOtherSha);
        Files.writeString(main.resolve("content.txt"), "failed edits");
        Files.writeString(other.resolve("content.txt"), "failed edits");
        Files.writeString(main.resolve("new.txt"), "new");
        git(main, "git", "add", "new.txt");
        NodeExecutionEntity first = NodeExecutionEntity.builder().id(firstId).runId(runId).nodeId("2")
                .nodeKind("ai").attemptNo(1).status(NodeExecutionStatus.SUCCEEDED).currentLine(true)
                .preAttemptSha(firstMainSha).checkpointRef(ref(runId, "main", firstId)).build();
        NodeExecutionEntity failed = NodeExecutionEntity.builder().id(failedId).runId(runId).nodeId("2")
                .nodeKind("ai").attemptNo(2).status(NodeExecutionStatus.FAILED).currentLine(true)
                .preAttemptSha(failedMainSha).checkpointRef(ref(runId, "main", failedId)).build();
        ExecutionNodeExecutionRepository executions = mock(ExecutionNodeExecutionRepository.class);
        when(executions.findById(failedId)).thenReturn(Optional.of(failed));
        when(executions.findByRunIdOrderByStartedAtAsc(runId)).thenReturn(List.of(first, failed));
        RunRepositoryWorkspaceService repositories = mock(RunRepositoryWorkspaceService.class);
        when(repositories.repositoriesForRun(run)).thenReturn(List.of(
                new RunRepositoryWorkspace(runId, "main", main, null, "main", "work", firstMainSha),
                new RunRepositoryWorkspace(runId, "other", other, null, "main", "work", firstOtherSha)));
        RunWorkspacePaths paths = mock(RunWorkspacePaths.class);
        when(paths.resolveRunWorkspaceRoot(run)).thenReturn(tempDir);
        when(paths.resolveRunScopeRoot(tempDir)).thenReturn(tempDir.resolve(".hgsdlc"));
        JsonPayloads payloads = new JsonPayloads(new ObjectMapper());
        ExecutionAuditEventRepository audits = mock(ExecutionAuditEventRepository.class);
        String checkpointPayload = payloads.toJson(Map.of("repositories", List.of(
                Map.of("alias", "main", "pre_attempt_sha", failedMainSha, "checkpoint_ref", ref(runId, "main", failedId)),
                Map.of("alias", "other", "pre_attempt_sha", failedOtherSha, "checkpoint_ref", ref(runId, "other", failedId)))));
        when(audits.findByRunIdAndEventTypeInAndNodeExecutionIdInOrderBySequenceNoAsc(
                runId, List.of("checkpoint_created", "checkpoint_loaded"), List.of(failedId))).thenReturn(List.of(
                AuditEventEntity.builder().runId(runId).nodeExecutionId(failedId)
                        .eventType("checkpoint_created").payloadJson(checkpointPayload).build()));
        RunGitCommandRunner runner = mock(RunGitCommandRunner.class);
        doAnswer(invocation -> {
            @SuppressWarnings("unchecked") List<String> command = invocation.getArgument(1);
            Path directory = invocation.getArgument(2);
            Process process = new ProcessBuilder(command).directory(directory.toFile()).start();
            String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            return new CommandResult(process.waitFor(), stdout, stderr, "", "");
        }).when(runner).runGitCommand(any(), anyList(), any(), any(), any());
        RevisitWorkspaceService service = new RevisitWorkspaceService(executions, runner, paths, payloads,
                null, repositories, null, audits);

        git(other, "git", "update-ref", ref(runId, "other", failedId), firstOtherSha);
        assertThrows(ConflictException.class, () -> service.rollbackFailedExecution(run, failedId));
        assertEquals("failed edits", Files.readString(main.resolve("content.txt")));
        git(other, "git", "update-ref", ref(runId, "other", failedId), failedOtherSha);

        var result = service.rollbackFailedExecution(run, failedId);

        assertEquals(failedMainSha, result.preAttemptSha());
        assertEquals(ref(runId, "main", failedId), result.checkpointRef());
        assertEquals("second", Files.readString(main.resolve("content.txt")));
        assertEquals("second", Files.readString(other.resolve("content.txt")));
        assertFalse(Files.exists(main.resolve("new.txt")));
        assertEquals(firstMainSha, git(main, "git", "rev-parse", ref(runId, "main", firstId)).trim());
        assertEquals(failedMainSha, git(main, "git", "rev-parse", ref(runId, "main", failedId)).trim());
        assertEquals(failedOtherSha, git(other, "git", "rev-parse", ref(runId, "other", failedId)).trim());
        assertEquals(failedMainSha, failed.getPreAttemptSha());
        assertEquals(ref(runId, "main", failedId), failed.getCheckpointRef());
        assertTrue(first.getCurrentLine());
        verify(executions, never()).saveAll(any());
    }

    @Test
    void failedAttemptFromAnotherRunIsRejectedBeforeGit() {
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).checkpointMode("PER_ATTEMPT").build();
        UUID failedId = UUID.randomUUID();
        ExecutionNodeExecutionRepository executions = mock(ExecutionNodeExecutionRepository.class);
        when(executions.findById(failedId)).thenReturn(Optional.of(NodeExecutionEntity.builder()
                .id(failedId).runId(UUID.randomUUID()).nodeId("2").nodeKind("ai")
                .status(NodeExecutionStatus.FAILED).currentLine(true).build()));
        RunGitCommandRunner runner = mock(RunGitCommandRunner.class);
        RevisitWorkspaceService service = new RevisitWorkspaceService(executions, runner,
                mock(RunWorkspacePaths.class), new JsonPayloads(new ObjectMapper()), null,
                mock(RunRepositoryWorkspaceService.class), null, mock(ExecutionAuditEventRepository.class));
        assertThrows(ConflictException.class, () -> service.rollbackFailedExecution(run, failedId));
        verifyNoInteractions(runner);
    }

    private String ref(UUID runId, String alias, UUID id) {
        return "refs/hgdlc/checkpoints/" + runId + "/2/" + alias + "/attempt-" + id;
    }

    private RunEntity newRun(String nodeId) {
        return creation.createRun(UUID.randomUUID(), ru.hgd.sdlc.runtime.support.RunTestProjects.activeProject(projects), "main", "test-flow", "{}", null,
                RunLaunchSource.RUN_CONSOLE, AiSessionMode.ISOLATED_ATTEMPT_SESSIONS, null,
                RunPublishMode.LOCAL, "work", RunPublishStatus.PENDING, RunPublishStatus.PENDING,
                RunPublishStatus.PENDING, nodeId, "test", null, null, "[]", null,
                "tester", Instant.now(), RunGateMode.REQUIRE_ALL_GATES, false, null,
                null, null, null, null, Map.of(), null, null, null, null);
    }

    private String init(Path root, String content) throws Exception {
        Files.createDirectories(root);
        git(root, "git", "init", "-b", "work");
        git(root, "git", "config", "user.name", "Test");
        git(root, "git", "config", "user.email", "test@example.com");
        Files.writeString(root.resolve("content.txt"), content);
        git(root, "git", "add", ".");
        git(root, "git", "commit", "-m", "first");
        return git(root, "git", "rev-parse", "HEAD").trim();
    }

    private String git(Path root, String... command) throws Exception {
        Process process = new ProcessBuilder(command).directory(root.toFile()).start();
        String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        if (process.waitFor() != 0) throw new AssertionError(String.join(" ", command) + ": " + stderr);
        return stdout;
    }
}
