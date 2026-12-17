package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DebugContinuationOptionsTest {
    @TempDir Path tempDir;
    private final UUID runId = UUID.randomUUID();
    private final RunEntity run = RunEntity.builder().id(runId).status(RunStatus.FAILED)
            .checkpointMode("PER_ATTEMPT").debugMode(true).launchSource(RunLaunchSource.FLOW_DEBUGGER).build();
    private final ExecutionNodeExecutionRepository executions = Mockito.mock(ExecutionNodeExecutionRepository.class);
    private final ExecutionAuditEventRepository audits = Mockito.mock(ExecutionAuditEventRepository.class);
    private final RevisitWorkspaceService workspace = Mockito.mock(RevisitWorkspaceService.class);
    private final RunRepositoryRepository repositories = Mockito.mock(RunRepositoryRepository.class);
    private final List<NodeExecutionEntity> attempts = new ArrayList<>();
    private final List<AuditEventEntity> events = new ArrayList<>();
    private DebugContinuationOptionsService service;

    @BeforeEach
    void setUp() {
        service = new DebugContinuationOptionsService(executions, audits, workspace, repositories,
                new JsonPayloads(new ObjectMapper()));
        Mockito.when(executions.findByRunIdAndNodeIdOrderByAttemptNoDesc(Mockito.eq(runId), Mockito.anyString()))
                .thenAnswer(call -> attempts.stream().filter(e -> e.getNodeId().equals(call.getArgument(1))).toList());
        Mockito.when(audits.findByRunIdAndEventTypeInAndNodeExecutionIdInOrderBySequenceNoAsc(
                        Mockito.eq(runId), Mockito.eq(List.of("node_execution_started")), Mockito.anyCollection()))
                .thenAnswer(call -> {
                    Collection<UUID> ids = call.getArgument(2);
                    return events.stream().filter(event -> "node_execution_started".equals(event.getEventType()))
                            .filter(event -> ids.contains(event.getNodeExecutionId())).toList();
                });
        Mockito.when(audits.findByRunIdAndEventTypeInOrderBySequenceNoAsc(Mockito.eq(runId), Mockito.anyCollection()))
                .thenAnswer(call -> {
                    Collection<String> types = call.getArgument(1);
                    return events.stream().filter(event -> types.contains(event.getEventType())).toList();
                });
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"RUN_START_REJECTED", "RUN_WORKSPACE_UNUSABLE", "RUN_START_INTERRUPTED"})
    void failedStartNeverOffersAnExistingDebugCheckpoint(String code) {
        var attempt = add("A", 1, NodeExecutionStatus.CRASHED, true, true);
        start(attempt);
        run.setStatus(RunStatus.CRASHED);
        run.setErrorCode(code);
        var options = service.options(run, "A", true);
        assertEquals("RUN_NOT_ELIGIBLE", options.getFirst().reason());
        assertFalse(options.getFirst().available());
        Mockito.verifyNoInteractions(workspace);
    }

    @Test
    void returnsBothActiveAttemptsOfSameNodeInAuditSequenceOrder() {
        var a1 = add("A", 1, NodeExecutionStatus.SUCCEEDED, true, true);
        var b1 = add("B", 1, NodeExecutionStatus.SUCCEEDED, true, true);
        var a2 = add("A", 2, NodeExecutionStatus.FAILED, true, true);
        var c1 = add("C", 1, NodeExecutionStatus.CANCELLED, true, true);
        start(a1, b1, a2, c1); // Every attempt has the same started_at.

        var options = service.options(run, "A", true);

        assertEquals(List.of(a1.getId(), a2.getId()), options.stream().map(o -> o.nodeExecutionId()).toList());
        assertTrue(options.stream().allMatch(DebugContinuationOptionsService.AttemptOption::available));
        assertEquals(List.of(1, 2), options.stream().map(o -> o.attemptNo()).toList());
        Mockito.verify(workspace).verifyCheckpointForOptions(run, a1.getId());
        Mockito.verify(workspace).verifyCheckpointForOptions(run, a2.getId());
        Mockito.verify(audits, Mockito.never()).findByRunIdOrderBySequenceNoAsc(runId);
    }

    @Test
    void reportsExcludedMissingInvalidAndMissingWorkspaceSeparately() {
        var excluded = add("A", 1, NodeExecutionStatus.SUCCEEDED, false, true);
        var missing = add("A", 2, NodeExecutionStatus.FAILED, true, false);
        var invalid = add("A", 3, NodeExecutionStatus.CANCELLED, true, true);
        var absent = add("A", 4, NodeExecutionStatus.SUCCEEDED, true, true);
        start(excluded, missing, invalid, absent);
        Mockito.doThrow(new ConflictException("Checkpoint audit does not match repository"))
                .when(workspace).verifyCheckpointForOptions(run, invalid.getId());
        Mockito.doThrow(new ConflictException("WORKSPACE_MISSING: repository is absent"))
                .when(workspace).verifyCheckpointForOptions(run, absent.getId());

        var options = service.options(run, "A", true);

        assertEquals(List.of("NOT_CURRENT_LINE", "CHECKPOINT_MISSING", "CHECKPOINT_INVALID", "WORKSPACE_MISSING"),
                options.stream().map(o -> o.reason()).toList());
        assertTrue(options.stream().noneMatch(DebugContinuationOptionsService.AttemptOption::available));
        Mockito.verify(workspace, Mockito.never()).verifyCheckpointForOptions(run, excluded.getId());
        Mockito.verify(workspace, Mockito.never()).verifyCheckpointForOptions(run, missing.getId());
    }

    @Test
    void malformedCheckpointAuditAndMissingRepositoryBindingAreUnavailable() {
        var badAudit = add("A", 1, NodeExecutionStatus.SUCCEEDED, true, true);
        var missingBinding = add("A", 2, NodeExecutionStatus.FAILED, true, true);
        start(badAudit, missingBinding);
        Mockito.doThrow(new ValidationException("Failed to parse JSON payload"))
                .when(workspace).verifyCheckpointForOptions(run, badAudit.getId());
        Mockito.doThrow(new ValidationException("Run repositories are missing"))
                .when(workspace).verifyCheckpointForOptions(run, missingBinding.getId());

        var options = service.options(run, "A", true);

        assertEquals(List.of("CHECKPOINT_INVALID", "CHECKPOINT_INVALID"),
                options.stream().map(DebugContinuationOptionsService.AttemptOption::reason).toList());
    }

    @Test
    void malformedCancellationAuditMakesRunIneligible() {
        var attempt = add("A", 1, NodeExecutionStatus.SUCCEEDED, true, true);
        start(attempt);
        run.setStatus(RunStatus.CANCELLED);
        events.add(AuditEventEntity.builder().eventType("run_cancelled").payloadJson("{").build());

        assertEquals("RUN_NOT_ELIGIBLE", service.options(run, "A", true).getFirst().reason());
        Mockito.verifyNoInteractions(workspace);
    }

    @Test
    void failedAndCancelledAiOrCommandAttemptsRemainAvailableWithPreAttemptCheckpoint() {
        var failedAi = add("ai", 1, NodeExecutionStatus.FAILED, true, true);
        var cancelledAi = add("ai", 2, NodeExecutionStatus.CANCELLED, true, true);
        var failedCommand = add("command", 1, NodeExecutionStatus.FAILED, true, true);
        var cancelledCommand = add("command", 2, NodeExecutionStatus.CANCELLED, true, true);
        failedCommand.setNodeKind("command");
        cancelledCommand.setNodeKind("command");
        start(failedAi, cancelledAi, failedCommand, cancelledCommand);

        assertTrue(service.options(run, "ai", true).stream()
                .allMatch(DebugContinuationOptionsService.AttemptOption::available));
        assertTrue(service.options(run, "command", true).stream()
                .allMatch(DebugContinuationOptionsService.AttemptOption::available));
    }

    @Test
    void activeRunAndStoppedRunWithLiveWorkerHaveNoAvailableOptions() {
        var attempt = add("A", 1, NodeExecutionStatus.SUCCEEDED, true, true);
        start(attempt);
        run.setStatus(RunStatus.RUNNING);
        var running = service.options(run, "A", true).getFirst();
        assertFalse(running.available());
        assertEquals("RUN_ACTIVE", running.reason());
        run.setStatus(RunStatus.CANCELLED);
        events.add(AuditEventEntity.builder().eventType("run_cancelled")
                .payloadJson("{\"from_status\":\"running\"}").build());
        Mockito.when(repositories.findByRunIdOrderBySelectionOrderAscAliasAsc(runId))
                .thenReturn(List.of(RunRepositoryEntity.builder().pushStatus(RunPublishStatus.PENDING).build()));
        var stopping = service.options(run, "A", false).getFirst();
        assertFalse(stopping.available());
        assertEquals("WORKER_ACTIVE", stopping.reason());
        assertTrue(service.options(run, "A", true).getFirst().available());
    }

    @Test
    void cancelledAfterPublishingStartedCannotContinue() {
        var attempt = add("A", 1, NodeExecutionStatus.SUCCEEDED, true, true);
        start(attempt);
        run.setStatus(RunStatus.CANCELLED);
        events.add(AuditEventEntity.builder().eventType("run_cancelled")
                .payloadJson("{\"from_status\":\"waiting_publish\"}").build());
        Mockito.when(repositories.findByRunIdOrderBySelectionOrderAscAliasAsc(runId))
                .thenReturn(List.of(RunRepositoryEntity.builder().pushStatus(RunPublishStatus.PENDING).build()));
        assertTrue(service.options(run, "A", true).getFirst().available());

        events.add(AuditEventEntity.builder().eventType("publish_started").build());
        assertEquals("PUBLISH_ALREADY_STARTED", service.options(run, "A", true).getFirst().reason());
        events.removeLast();
        Mockito.when(repositories.findByRunIdOrderBySelectionOrderAscAliasAsc(runId))
                .thenReturn(List.of(RunRepositoryEntity.builder().pushStatus(RunPublishStatus.RUNNING).build()));
        assertEquals("PUBLISH_ALREADY_STARTED", service.options(run, "A", true).getFirst().reason());
    }

    @Test
    void exactCheckpointVerificationReadsAuditAndRefWithoutRestoringFiles() throws Exception {
        var a1 = add("A", 1, NodeExecutionStatus.SUCCEEDED, true, true);
        var a2 = add("A", 2, NodeExecutionStatus.FAILED, true, true);
        var git = Mockito.mock(RunGitCommandRunner.class);
        var paths = Mockito.mock(RunWorkspacePaths.class);
        var runRepositories = Mockito.mock(RunRepositoryWorkspaceService.class);
        var checkpointAudits = Mockito.mock(ExecutionAuditEventRepository.class);
        var primary = tempDir.resolve("main");
        Files.createDirectories(primary);
        Mockito.when(paths.resolveRunWorkspaceRoot(run)).thenReturn(tempDir);
        Mockito.when(paths.resolveRunScopeRoot(tempDir)).thenReturn(tempDir.resolve(".hgsdlc"));
        Mockito.when(runRepositories.repositoriesForRun(run)).thenReturn(List.of(
                new RunRepositoryWorkspace(runId, "main", primary, "local", "main", "work", "base")));
        String ref = "refs/hgdlc/checkpoints/" + runId + "/A/main/attempt-" + a1.getId();
        a1.setCheckpointRef(ref);
        String auditJson = "{\"repositories\":[{\"alias\":\"main\",\"pre_attempt_sha\":\"abc123\","
                + "\"checkpoint_ref\":\"" + ref + "\"}]}";
        Mockito.when(checkpointAudits.findByRunIdAndEventTypeInAndNodeExecutionIdInOrderBySequenceNoAsc(
                runId, List.of("checkpoint_created", "checkpoint_loaded"), List.of(a1.getId()))).thenReturn(List.of(
                AuditEventEntity.builder().nodeExecutionId(a1.getId()).eventType("checkpoint_created")
                        .payloadJson(auditJson).build()));
        Mockito.when(executions.findByIdAndRunId(a1.getId(), runId)).thenReturn(java.util.Optional.of(a1));
        Mockito.when(executions.findByIdAndRunId(a2.getId(), runId)).thenReturn(java.util.Optional.of(a2));
        Mockito.when(git.runGitCommand(Mockito.eq(runId), Mockito.anyList(), Mockito.eq(primary),
                Mockito.any(Path.class), Mockito.any(Path.class))).thenAnswer(call -> {
            List<String> command = call.getArgument(1);
            String output = command.contains("--abbrev-ref") ? "work\n" : "abc123\n";
            return new CommandResult(0, output, "", "", "");
        });
        var realWorkspace = new RevisitWorkspaceService(executions, git, paths,
                new JsonPayloads(new ObjectMapper()), null, runRepositories, null, checkpointAudits);

        Mockito.when(git.readWorkBranch(primary)).thenReturn(new CommandResult(0, "work\n", "", null, null));
        Mockito.when(git.readCheckpointCommit(primary, ref)).thenReturn(new CommandResult(0, "abc123\n", "", null, null));
        realWorkspace.verifyCheckpointForOptions(run, a1.getId());
        Mockito.verify(git, Mockito.never()).runGitCommand(Mockito.any(), Mockito.anyList(),
                Mockito.any(Path.class), Mockito.any(Path.class), Mockito.any(Path.class));
        Mockito.when(git.readCheckpointCommit(primary, ref)).thenReturn(new CommandResult(0, "different\n", "", null, null));
        assertThrows(ConflictException.class, () -> realWorkspace.verifyCheckpointForOptions(run, a1.getId()));

        var frozen = realWorkspace.verifyCheckpoint(run, a1.getId());

        assertEquals(a1.getId(), frozen.executionId());
        assertEquals("abc123", frozen.repositories().getFirst().commitSha());
        Mockito.verify(git, Mockito.never()).runGitCommand(Mockito.eq(runId),
                Mockito.argThat(command -> command.contains("restore") || command.contains("clean")
                        || command.contains("update-ref")), Mockito.eq(primary),
                Mockito.any(Path.class), Mockito.any(Path.class));
        assertThrows(ConflictException.class, () -> realWorkspace.verifyCheckpoint(run, a2.getId()));
        Files.delete(primary);
        assertTrue(assertThrows(ConflictException.class,
                () -> realWorkspace.verifyCheckpoint(run, a1.getId())).getMessage().startsWith("WORKSPACE_MISSING"));
        Files.createDirectories(primary);
        Mockito.reset(git);
        Mockito.when(git.runGitCommand(Mockito.eq(runId), Mockito.anyList(), Mockito.eq(primary),
                Mockito.any(Path.class), Mockito.any(Path.class))).thenAnswer(call -> {
            List<String> command = call.getArgument(1);
            Path stdout = call.getArgument(3);
            int exit = stdout.getFileName().toString().startsWith("reconcile") ? 1 : 0;
            String output = command.contains("--abbrev-ref") ? "work\n" : "abc123\n";
            return new CommandResult(exit, output, "", "", "");
        });

        realWorkspace.restoreCheckpoint(run, frozen);

        Mockito.verify(git).runGitCommand(Mockito.eq(runId), Mockito.eq(List.of("git", "restore",
                "--source=abc123", "--staged", "--worktree", "--", ".")), Mockito.eq(primary),
                Mockito.any(Path.class), Mockito.any(Path.class));
        Mockito.verify(git, Mockito.never()).runGitCommand(Mockito.eq(runId),
                Mockito.argThat(command -> command.contains("update-ref")), Mockito.eq(primary),
                Mockito.any(Path.class), Mockito.any(Path.class));
    }

    private NodeExecutionEntity add(String nodeId, int attemptNo, NodeExecutionStatus status,
            boolean currentLine, boolean checkpoint) {
        var execution = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(runId).nodeId(nodeId)
                .nodeKind("ai").attemptNo(attemptNo).status(status).currentLine(currentLine)
                .startedAt(Instant.parse("2026-11-05T10:00:00Z"))
                .preAttemptSha(checkpoint ? "abc123" : null)
                .checkpointRef(checkpoint ? "refs/hgdlc/checkpoints/" + runId + "/" + nodeId
                        + "/main/attempt-" + UUID.randomUUID() : null).build();
        attempts.add(execution);
        return execution;
    }

    private void start(NodeExecutionEntity... ordered) {
        for (var execution : ordered) {
            var event = AuditEventEntity.builder().nodeExecutionId(execution.getId())
                    .eventType("node_execution_started").build();
            event.setSequenceNo(events.size() + 1L);
            events.add(event);
        }
    }
}
