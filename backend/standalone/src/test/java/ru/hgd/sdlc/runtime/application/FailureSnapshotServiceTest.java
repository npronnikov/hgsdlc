package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunOwnerFailureSnapshot;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository.OwnedRun;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.CaptureFailureSnapshotOutcome;
import ru.hgd.sdlc.application.execution.service.FailureSnapshotService;
import ru.hgd.sdlc.application.execution.service.FailureSnapshotTxService;
import ru.hgd.sdlc.application.execution.support.FailureSnapshotGitService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.FailureSnapshotOperationEntity;
import ru.hgd.sdlc.domain.execution.FailureSnapshotStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FailureSnapshotServiceTest {
    @TempDir Path temporary;

    private final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    private final RunRepositoryRepository bindings = mock(RunRepositoryRepository.class);
    private final FailureSnapshotGitService git = mock(FailureSnapshotGitService.class);
    private final RunWorkspacePaths paths = mock(RunWorkspacePaths.class);
    private final WorkspacePort workspace = mock(WorkspacePort.class);
    private final ExecutionAuditEventRepository audits = mock(ExecutionAuditEventRepository.class);
    private final JsonPayloads json = new JsonPayloads(new ObjectMapper());
    private final MemoryOperations operations = new MemoryOperations();
    private FailureSnapshotService service;
    private RunEntity run;
    private String branch;
    private RunRepositoryEntity main;

    @BeforeEach
    void setUp() throws Exception {
        UUID runId = UUID.randomUUID();
        Path runRoot = Files.createDirectory(temporary.resolve(runId.toString()));
        branch = "failure/" + runId;
        run = RunEntity.builder().id(runId).projectId(UUID.randomUUID()).status(RunStatus.FAILED)
                .publishMode(RunPublishMode.BRANCH).publishStatus(RunPublishStatus.SUCCEEDED)
                .currentNodeId("node").errorCode("UNKNOWN_ERROR").debugMode(true)
                .workspaceRoot(runRoot.toString()).build();
        main = binding(runId, "main");
        when(runs.findById(runId)).thenAnswer(invocation -> Optional.of(run));
        when(bindings.findByRunIdOrderBySelectionOrderAscAliasAsc(runId)).thenAnswer(invocation -> List.of(main));
        when(paths.resolveRunWorkspaceRoot(run)).thenReturn(runRoot);
        when(workspace.isDirectory(any())).thenAnswer(invocation -> Files.isDirectory(invocation.getArgument(0)));
        when(audits.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        service = new FailureSnapshotService(runs, bindings, operations, git,
                new FailureSnapshotTxService(operations, audits, json), new RunWorkflowLockService(),
                paths, workspace, json);
    }

    @Test
    void availabilityUsesDbConditionsBeforeOneDirectoryCheck() {
        for (RunPublishMode mode : List.of(RunPublishMode.BRANCH, RunPublishMode.DIRECT_PUSH, RunPublishMode.PR)) {
            run.setPublishMode(mode);
            for (String error : List.of("UNKNOWN_ERROR", "HUMAN_REJECTED", "CHECKPOINT_FAILED")) {
                run.setErrorCode(error);
                assertTrue(service.isAvailable(run, List.of(main)));
            }
        }
        verify(workspace, times(9)).isDirectory(any());
        clearInvocations(workspace);
        run.setPublishMode(RunPublishMode.LOCAL);
        assertFalse(service.isAvailable(run, List.of(main)));
        run.setPublishMode(null);
        assertFalse(service.isAvailable(run, List.of(main)));
        run.setPublishMode(RunPublishMode.BRANCH);
        run.setStatus(RunStatus.RUNNING);
        assertFalse(service.isAvailable(run, List.of(main)));
        run.setStatus(RunStatus.FAILED);
        run.setClearedAt(Instant.now());
        assertFalse(service.isAvailable(run, List.of(main)));
        run.setClearedAt(null);
        main.setRepoUrl(" ");
        assertFalse(service.isAvailable(run, List.of(main)));
        verifyNoInteractions(workspace);
        main.setRepoUrl("https://example.test/repo.git");
        doReturn(false).when(workspace).isDirectory(any());
        assertFalse(service.isAvailable(run, List.of(main)));
        verify(workspace).isDirectory(any());
    }

    @Test
    void liveAvailabilityUsesTheOwnerAndPropagatesItsOutage() {
        var owner = mock(RunOwnerFailureSnapshot.class);
        ReflectionTestUtils.invokeMethod(service, "setOwnerRouting", owner);
        String authorization = "Bearer snapshot-test";
        when(owner.isAvailable(run.getId(), authorization)).thenReturn(true)
                .thenThrow(new RunWorkerUnavailableException("Run owner is offline"));

        assertTrue(service.isAvailable(ru.hgd.sdlc.application.execution.service.RuntimeViewMapper.run(run),
                        List.of(ru.hgd.sdlc.application.execution.service.RuntimeViewMapper.repository(main)), authorization));
        assertThrows(RunWorkerUnavailableException.class,
                () -> service.isAvailable(ru.hgd.sdlc.application.execution.service.RuntimeViewMapper.run(run),
                        List.of(ru.hgd.sdlc.application.execution.service.RuntimeViewMapper.repository(main)), authorization));
        verifyNoInteractions(workspace, git);
    }

    @Test
    void lostCaptureAcknowledgementReadsTheOriginalReceipt() throws Exception {
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("main"));
        String sha = "d".repeat(40);
        when(git.capture(eq(run), any(), any(), eq(branch))).thenReturn(new FailureSnapshotGitService.CaptureResult(null, sha));
        when(git.pushAndVerify(eq(run), any(), eq(sha), eq(branch))).thenReturn(
                new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.PUSHED, sha, null));
        String key = UUID.randomUUID().toString();
        String authorization = "Bearer snapshot-test";
        var owner = mock(RunOwnerFailureSnapshot.class);
        when(owner.capture(run.getId(), key, null, authorization)).thenAnswer(invocation -> {
            service.capture(run.getId(), key, "operator");
            throw new RunWorkerUnavailableException("Run owner disconnected");
        });
        ReflectionTestUtils.invokeMethod(service, "setOwnerRouting", owner);

        var outcome = service.capture(run.getId(), key, null, "operator", authorization);
        var receipt = service.findByRequest(run.getId(), key).orElseThrow();

        assertEquals(receipt, outcome.snapshot());
        assertEquals(receipt, service.capture(run.getId(), key, null, "operator", authorization).snapshot());
        assertEquals(receipt, service.retryPush(run.getId(), receipt.operationId(), "operator", authorization));
        verify(owner).capture(run.getId(), key, null, authorization);
        verifyNoMoreInteractions(owner);
        verify(git).capture(eq(run), any(), eq(receipt.operationId()), eq(branch));
    }

    @Test
    void changedRunVersionCannotConfirmAPushAndRetryUsesTheSamePin() throws Exception {
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("main"));
        var queue = mock(RunWorkerQueueRepository.class);
        var identity = new Identity("worker", UUID.randomUUID());
        var firstFence = new RunWork(run.getId(), identity.workerId(), identity.incarnationId(), 1, "node", null);
        var secondFence = new RunWork(run.getId(), identity.workerId(), identity.incarnationId(), 2, "node", null);
        var owner = new OwnedRun(firstFence, RunStatus.FAILED);
        var current = new OwnedRun(secondFence, RunStatus.FAILED);
        var changed = new AtomicBoolean();
        when(queue.lockForTransition(firstFence, RunStatus.FAILED)).thenAnswer(invocation -> !changed.get());
        when(queue.lockForTransition(secondFence, RunStatus.FAILED)).thenReturn(true);
        when(queue.findOwnedRun(identity, run.getId())).thenReturn(Optional.of(current));
        var transactions = new FailureSnapshotTxService(operations, audits, json);
        ReflectionTestUtils.invokeMethod(transactions, "setWorkerQueue", queue);
        service = new FailureSnapshotService(runs, bindings, operations, git, transactions,
                new RunWorkflowLockService(), paths, workspace, json);
        var pin = new FailureSnapshotGitService.CaptureResult("c".repeat(40), "d".repeat(40));
        when(git.capture(eq(run), any(), any(), eq(branch))).thenReturn(pin);
        when(git.findPinnedSnapshot(eq(run), any(), any(), eq(branch))).thenReturn(Optional.of(pin));
        when(git.pushAndVerify(eq(run), any(), eq(pin.snapshotSha()), eq(branch))).thenAnswer(invocation -> {
            changed.set(true);
            return new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.PUSHED,
                    pin.snapshotSha(), null);
        });
        String key = UUID.randomUUID().toString();

        assertThrows(ConflictException.class, () -> service.captureOwned(owner, key, null, "operator"));
        var pending = service.findByRequest(run.getId(), key).orElseThrow();
        assertEquals(FailureSnapshotStatus.PENDING, pending.status());
        assertEquals(pin.snapshotSha(), pending.repositories().getFirst().snapshotSha());
        assertEquals("PENDING", pending.repositories().getFirst().pushStatus());

        var retried = service.retryPushOwned(current, pending.operationId(), "operator");

        assertEquals(pending.operationId(), retried.operationId());
        assertEquals(pin.snapshotSha(), retried.repositories().getFirst().snapshotSha());
        assertEquals(FailureSnapshotStatus.SUCCEEDED, retried.status());
        verify(git).capture(eq(run), any(), eq(pending.operationId()), eq(branch));
        verify(git, times(2)).pushAndVerify(eq(run), any(), eq(pin.snapshotSha()), eq(branch));
    }

    @Test
    void explicitRetryRecoversTheOriginalPinAndMarksUncapturedRepositories() throws Exception {
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("main"));
        var worker = mock(RunWorkerQueueRepository.class);
        var fence = new RunWork(run.getId(), "worker-0", UUID.randomUUID(), 1, "node", null);
        when(worker.lockForTransition(fence, RunStatus.FAILED)).thenReturn(true);
        var transactions = new FailureSnapshotTxService(operations, audits, json);
        ReflectionTestUtils.invokeMethod(transactions, "setWorkerQueue", worker);
        service = new FailureSnapshotService(runs, bindings, operations, git, transactions,
                new RunWorkflowLockService(), paths, workspace, json);
        var operation = operations.createIfAbsent(FailureSnapshotOperationEntity.builder().id(UUID.randomUUID())
                .runId(run.getId()).requestKey(UUID.randomUUID().toString()).requestedBy("operator")
                .branchName("failure/" + run.getId()).status(FailureSnapshotStatus.PENDING)
                .hasUnresolvedLocalSnapshot(true).repositoryStatesJson("""
                        {"main":{"status":"CAPTURING"},"unused":{"status":"PENDING"}}
                        """).build());
        var pin = new FailureSnapshotGitService.CaptureResult("c".repeat(40), "d".repeat(40));
        when(git.findPinnedSnapshot(eq(run), any(), eq(operation.getId()), eq(branch))).thenReturn(Optional.of(pin));
        when(git.pushAndVerify(eq(run), any(), eq(pin.snapshotSha()), eq(branch)))
                .thenReturn(new FailureSnapshotGitService.PushOutcome(
                        FailureSnapshotGitService.PushStatus.PUSHED, pin.snapshotSha(), null));

        var receipt = service.retryPushOwned(new OwnedRun(fence, RunStatus.FAILED), operation.getId(), "operator");
        assertEquals(operation.getId(), receipt.operationId());
        assertEquals(FailureSnapshotStatus.PARTIAL, receipt.status());
        assertEquals(pin.snapshotSha(), receipt.repositories().getFirst().snapshotSha());
        assertEquals("PUSHED", receipt.repositories().getFirst().pushStatus());
        assertNull(receipt.repositories().getLast().snapshotSha());
        assertEquals("CAPTURE_INTERRUPTED", receipt.repositories().getLast().errorCode());
        verify(git, never()).capture(any(), any(), any(), any());
        verify(audits).save(argThat(event -> "failure_snapshot_captured".equals(event.getEventType())
                && event.getActorId().equals("operator")));
    }

    @Test
    void unchangedFirstTreeReturnsNothingToSaveWithoutOperationOrGitMutation() throws Exception {
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("main"));
        when(git.compareCurrentTree(eq(run), any(), isNull())).thenReturn(
                new FailureSnapshotGitService.CurrentTreeComparison(true, false, true));

        var outcome = service.capture(run.getId(), UUID.randomUUID().toString(), "operator");

        assertEquals(CaptureFailureSnapshotOutcome.Kind.NOTHING_TO_SAVE, outcome.kind());
        assertNull(outcome.snapshot());
        assertEquals(0, operations.size());
        verify(git, never()).capture(any(), any(), any(), any());
        verify(git, never()).pushAndVerify(any(), any(), anyString(), any());
        verifyNoInteractions(audits);
    }

    @Test
    void committedChangesAheadOfBaselineAreCapturedEvenWhenTreeMatchesHead() throws Exception {
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("main"));
        main.setBaseHeadSha("b".repeat(40));
        String sha = "d".repeat(40);
        when(git.compareCurrentTree(eq(run), any(), isNull())).thenReturn(
                new FailureSnapshotGitService.CurrentTreeComparison(true, false, false));
        when(git.capture(eq(run), any(), any(), eq(branch))).thenReturn(new FailureSnapshotGitService.CaptureResult(null, sha));
        when(git.pushAndVerify(eq(run), any(), eq(sha), eq(branch))).thenReturn(
                new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.PUSHED, sha, null));

        var outcome = service.capture(run.getId(), UUID.randomUUID().toString(), "operator");

        assertEquals(CaptureFailureSnapshotOutcome.Kind.PROCESSED, outcome.kind());
        assertEquals(FailureSnapshotStatus.SUCCEEDED, outcome.snapshot().status());
        assertEquals(1, operations.size());
        verify(git).capture(eq(run), any(), any(), eq(branch));
    }

    @Test
    void uncommittedChangesAreCapturedRegardlessOfBaselineComparison() throws Exception {
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("main"));
        String sha = "c".repeat(40);
        when(git.compareCurrentTree(eq(run), any(), isNull())).thenReturn(
                new FailureSnapshotGitService.CurrentTreeComparison(false, false, true));
        when(git.capture(eq(run), any(), any(), eq(branch))).thenReturn(new FailureSnapshotGitService.CaptureResult(null, sha));
        when(git.pushAndVerify(eq(run), any(), eq(sha), eq(branch))).thenReturn(
                new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.PUSHED, sha, null));

        var outcome = service.capture(run.getId(), UUID.randomUUID().toString(), "operator");

        assertEquals(CaptureFailureSnapshotOutcome.Kind.PROCESSED, outcome.kind());
        verify(git).capture(eq(run), any(), any(), eq(branch));
    }

    @Test
    void matchingPreviouslyPushedTreeReturnsExistingSnapshotWithoutNewOperation() throws Exception {
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("main"));
        String sha = "a".repeat(40);
        when(git.capture(eq(run), any(), any(), eq(branch))).thenReturn(new FailureSnapshotGitService.CaptureResult(null, sha));
        when(git.pushAndVerify(eq(run), any(), eq(sha), eq(branch))).thenReturn(
                new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.PUSHED, sha, null));
        String originalKey = UUID.randomUUID().toString();
        var first = service.capture(run.getId(), originalKey, "operator");
        when(git.compareCurrentTree(eq(run), any(), eq(sha))).thenReturn(
                new FailureSnapshotGitService.CurrentTreeComparison(false, true));

        var repeated = service.capture(run.getId(), UUID.randomUUID().toString(), "operator");
        var sameKey = service.capture(run.getId(), originalKey, "operator");

        assertEquals(CaptureFailureSnapshotOutcome.Kind.ALREADY_PUSHED, repeated.kind());
        assertEquals(first.snapshot(), repeated.snapshot());
        assertEquals(CaptureFailureSnapshotOutcome.Kind.PROCESSED, sameKey.kind());
        assertEquals(1, operations.size());
        verify(git, times(1)).capture(eq(run), any(), any(), eq(branch));
        verify(git, times(1)).pushAndVerify(eq(run), any(), eq(sha), eq(branch));
    }

    @Test
    void changedTreeInOneSelectedRepositoryCreatesNewOperation() throws Exception {
        RunRepositoryEntity other = binding(run.getId(), "other");
        when(bindings.findByRunIdOrderBySelectionOrderAscAliasAsc(run.getId())).thenReturn(List.of(main, other));
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("main"));
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("other"));
        String mainSha = "e".repeat(40), otherSha = "f".repeat(40);
        when(git.capture(eq(run), any(), any(), eq(branch))).thenAnswer(invocation -> {
            String alias = invocation.<ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace>getArgument(1).alias();
            return new FailureSnapshotGitService.CaptureResult(null, alias.equals("main") ? mainSha : otherSha);
        });
        when(git.pushAndVerify(eq(run), any(), anyString(), eq(branch))).thenAnswer(invocation ->
                new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.PUSHED,
                        invocation.getArgument(2), null));
        var first = service.capture(run.getId(), UUID.randomUUID().toString(), "operator");
        when(git.compareCurrentTree(eq(run), any(), anyString())).thenAnswer(invocation -> {
            String alias = invocation.<ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace>getArgument(1).alias();
            return new FailureSnapshotGitService.CurrentTreeComparison(false, alias.equals("main"));
        });

        var second = service.capture(run.getId(), UUID.randomUUID().toString(), "operator");

        assertEquals(CaptureFailureSnapshotOutcome.Kind.PROCESSED, second.kind());
        assertNotEquals(first.snapshot().operationId(), second.snapshot().operationId());
        assertEquals(2, operations.size());
    }

    @Test
    void newKeyAfterMatchingPartialTreeCreatesDistinctOperationAndReplaysOwnSnapshot() throws Exception {
        RunRepositoryEntity other = binding(run.getId(), "other");
        when(bindings.findByRunIdOrderBySelectionOrderAscAliasAsc(run.getId())).thenReturn(List.of(main, other));
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("main"));
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("other"));
        String mainSha = "b".repeat(40), otherSha = "c".repeat(40);
        when(git.capture(eq(run), any(), any(), eq(branch))).thenAnswer(invocation -> {
            String alias = invocation.<ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace>getArgument(1).alias();
            return new FailureSnapshotGitService.CaptureResult(null, alias.equals("main") ? mainSha : otherSha);
        });
        when(git.pushAndVerify(eq(run), any(), eq(mainSha), eq(branch))).thenReturn(
                new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.PUSHED, mainSha, null));
        when(git.pushAndVerify(eq(run), any(), eq(otherSha), eq(branch)))
                .thenReturn(new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.UNVERIFIED,
                        null, "FAILURE_SNAPSHOT_REMOTE_UNVERIFIED"))
                .thenReturn(new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.PUSHED,
                        otherSha, null));
        var first = service.capture(run.getId(), UUID.randomUUID().toString(), "operator");
        assertEquals(FailureSnapshotStatus.PARTIAL, first.snapshot().status());
        when(git.compareCurrentTree(eq(run), any(), anyString())).thenReturn(
                new FailureSnapshotGitService.CurrentTreeComparison(false, true));
        when(git.findPinnedSnapshot(eq(run), any(), eq(first.snapshot().operationId()), eq(branch))).thenAnswer(invocation -> {
            String alias = invocation.<ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace>getArgument(1).alias();
            return Optional.of(new FailureSnapshotGitService.CaptureResult(null,
                    alias.equals("main") ? mainSha : otherSha));
        });

        String secondKey = UUID.randomUUID().toString();
        var second = service.capture(run.getId(), secondKey, "operator");
        when(git.compareCurrentTree(eq(run), any(), anyString())).thenReturn(
                new FailureSnapshotGitService.CurrentTreeComparison(false, false));
        var replayed = service.capture(run.getId(), secondKey, "operator");

        assertEquals(CaptureFailureSnapshotOutcome.Kind.PROCESSED, second.kind());
        assertNotEquals(first.snapshot().operationId(), second.snapshot().operationId());
        assertEquals(FailureSnapshotStatus.SUCCEEDED, second.snapshot().status());
        assertEquals(second.snapshot(), replayed.snapshot());
        assertEquals(2, operations.size());
        verify(git, times(4)).capture(eq(run), any(), any(), eq(branch));
        verify(git, times(2)).pushAndVerify(eq(run), any(), eq(mainSha), eq(branch));
        verify(git, times(3)).pushAndVerify(eq(run), any(), eq(otherSha), eq(branch));
    }

    @Test
    void newKeyAfterMissingOldPinCreatesNewOperationWithoutClaimingAlreadyPushed() throws Exception {
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("main"));
        String sha = "d".repeat(40);
        when(git.capture(eq(run), any(), any(), eq(branch))).thenReturn(new FailureSnapshotGitService.CaptureResult(null, sha));
        when(git.pushAndVerify(eq(run), any(), eq(sha), eq(branch))).thenReturn(
                new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.UNVERIFIED,
                        null, "FAILURE_SNAPSHOT_REMOTE_UNVERIFIED"));
        var first = service.capture(run.getId(), UUID.randomUUID().toString(), "operator");
        when(git.compareCurrentTree(eq(run), any(), eq(sha))).thenReturn(
                new FailureSnapshotGitService.CurrentTreeComparison(false, true));

        var second = service.capture(run.getId(), UUID.randomUUID().toString(), "operator");
        assertEquals(CaptureFailureSnapshotOutcome.Kind.PROCESSED, second.kind());
        assertNotEquals(first.snapshot().operationId(), second.snapshot().operationId());
        assertEquals(2, operations.size());
        verify(git, times(2)).capture(eq(run), any(), any(), eq(branch));
        verify(git, times(2)).pushAndVerify(eq(run), any(), eq(sha), eq(branch));
    }

    @Test
    void capturePersistsAllPinsBeforePushAndDoesNotChangeRunPublicationState() throws Exception {
        RunRepositoryEntity other = binding(run.getId(), "other");
        RunRepositoryEntity missing = binding(run.getId(), "missing");
        missing.setPrUrl("https://example.test/pr/1");
        when(bindings.findByRunIdOrderBySelectionOrderAscAliasAsc(run.getId())).thenReturn(List.of(main, other, missing));
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("main"));
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("other"));
        String firstSha = "a".repeat(40), secondSha = "b".repeat(40);
        when(git.capture(eq(run), any(), any(), eq(branch))).thenAnswer(invocation -> {
            String alias = invocation.<ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace>getArgument(1).alias();
            return new FailureSnapshotGitService.CaptureResult(null, alias.equals("main") ? firstSha : secondSha);
        });
        when(git.pushAndVerify(eq(run), any(), anyString(), eq(branch))).thenAnswer(invocation -> {
            Map<String, Object> persisted = json.parseMap(operations.first().getRepositoryStatesJson());
            assertNotNull(((Map<?, ?>) persisted.get("main")).get("snapshot_sha"));
            assertNotNull(((Map<?, ?>) persisted.get("other")).get("snapshot_sha"));
            String sha = invocation.getArgument(2);
            if (sha.equals(secondSha)) {
                assertEquals(FailureSnapshotStatus.PENDING, operations.first().getStatus(),
                        "a pushed repository must not make an in-progress operation look terminal");
            }
            return sha.equals(firstSha)
                    ? new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.PUSHED, firstSha, null)
                    : new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.FAILED, null, "FAILURE_SNAPSHOT_PUSH_FAILED");
        });
        var result = service.capture(run.getId(), UUID.randomUUID().toString(), "operator").snapshot();
        assertEquals(FailureSnapshotStatus.PARTIAL, result.status());
        assertEquals(3, result.repositories().size());
        assertEquals("FAILURE_SNAPSHOT_CHECKOUT_MISSING", result.repositories().get(2).errorCode());
        assertEquals(RunStatus.FAILED, run.getStatus());
        assertEquals(RunPublishStatus.SUCCEEDED, run.getPublishStatus());
        assertEquals("https://example.test/pr/1", missing.getPrUrl());
        assertEquals(RunPublishStatus.PENDING, missing.getPrStatus());
        verify(audits, times(2)).save(argThat(event -> "failure_snapshot_captured".equals(event.getEventType())));
        verify(audits, times(1)).save(argThat(event -> "failure_snapshot_push_result".equals(event.getEventType())
                && event.getPayloadJson().contains("PUSHED")));
    }

    @Test
    void sameKeyResumesPinnedShaWithoutRecaptureAndRetryPushWorksAfterRunChanges() throws Exception {
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("main"));
        String sha = "c".repeat(40);
        when(git.capture(eq(run), any(), any(), eq(branch))).thenReturn(new FailureSnapshotGitService.CaptureResult(null, sha));
        when(git.findPinnedSnapshot(eq(run), any(), any(), eq(branch)))
                .thenThrow(new FailureSnapshotGitService.SnapshotException("FAILURE_SNAPSHOT_REMOTE_UNVERIFIED", "offline"));
        when(git.findPinnedSnapshotLocally(eq(run), any(), any())).thenReturn(Optional.of(
                new FailureSnapshotGitService.CaptureResult(null, sha)));
        when(git.pushAndVerify(eq(run), any(), eq(sha), eq(branch)))
                .thenReturn(new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.UNVERIFIED,
                        null, "FAILURE_SNAPSHOT_REMOTE_UNVERIFIED"))
                .thenReturn(new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.PUSHED, sha, null));
        String key = UUID.randomUUID().toString();
        var first = service.capture(run.getId(), key, "operator").snapshot();
        assertEquals(FailureSnapshotStatus.FAILED, first.status());
        run.setStatus(RunStatus.RUNNING);
        var second = service.retryPush(run.getId(), first.operationId(), "operator");
        assertEquals(FailureSnapshotStatus.SUCCEEDED, second.status());
        assertEquals(sha, second.repositories().getFirst().snapshotSha());
        service.capture(run.getId(), key, "operator");
        verify(git, times(1)).capture(eq(run), any(), any(), eq(branch));
        verify(audits, times(1)).save(argThat(event -> "failure_snapshot_captured".equals(event.getEventType())));
        verify(audits, times(1)).save(argThat(event -> "failure_snapshot_push_result".equals(event.getEventType())
                && event.getPayloadJson().contains("PUSHED")));
    }

    @Test
    void noCheckoutRejectsPostButAvailableFlagCanBeTrue() {
        assertTrue(service.isAvailable(run, List.of(main)));
        String key = UUID.randomUUID().toString();
        assertThrows(ConflictException.class, () -> service.capture(run.getId(), key, "operator"));
        assertThrows(ConflictException.class, () -> service.capture(run.getId(), key, "operator"));
        Path alias = temporary.resolve(run.getId().toString()).resolve("main");
        assertDoesNotThrow(() -> Files.createDirectory(alias));
        doThrow(new FailureSnapshotGitService.SnapshotException("FAILURE_SNAPSHOT_CHECKOUT_INVALID", "invalid root"))
                .when(git).validateCheckout(eq(run), any());
        assertThrows(ConflictException.class, () -> service.capture(run.getId(), UUID.randomUUID().toString(), "operator"));
        verify(git, never()).capture(any(), any(), any(), any());
        verify(git, never()).pushAndVerify(any(), any(), anyString(), any());
    }

    @Test
    void newKeyCreatesAnotherOperationAfterLaterFailure() throws Exception {
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("main"));
        String firstSha = "d".repeat(40), secondSha = "e".repeat(40);
        java.util.concurrent.atomic.AtomicInteger captureCount = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger firstPushCount = new java.util.concurrent.atomic.AtomicInteger();
        when(git.capture(eq(run), any(), any(), eq(branch)))
                .thenAnswer(invocation -> {
                    if (captureCount.incrementAndGet() == 1) {
                        return new FailureSnapshotGitService.CaptureResult(null, firstSha);
                    }
                    assertEquals(2, firstPushCount.get(),
                            "older pinned operation must be retried before a new capture");
                    return new FailureSnapshotGitService.CaptureResult(null, secondSha);
                });
        when(git.pushAndVerify(eq(run), any(), anyString(), eq(branch))).thenAnswer(invocation -> {
            String sha = invocation.getArgument(2);
            if (sha.equals(firstSha) && firstPushCount.incrementAndGet() <= 2) {
                return new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.UNVERIFIED,
                        null, "FAILURE_SNAPSHOT_REMOTE_UNVERIFIED");
            }
            return new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.PUSHED, sha, null);
        });
        var first = service.capture(run.getId(), UUID.randomUUID().toString(), "operator").snapshot();
        assertEquals(FailureSnapshotStatus.FAILED, first.status());
        when(git.findPinnedSnapshot(eq(run), any(), eq(first.operationId()), eq(branch)))
                .thenReturn(Optional.of(new FailureSnapshotGitService.CaptureResult(null, firstSha)));
        run.setStatus(RunStatus.RUNNING);
        run.setStatus(RunStatus.FAILED);
        var second = service.capture(run.getId(), UUID.randomUUID().toString(), "operator").snapshot();
        assertEquals(FailureSnapshotStatus.SUCCEEDED, operations.first().getStatus(),
                "later verified descendant must close the older operation");
        assertNotEquals(first.operationId(), second.operationId());
        assertEquals(firstSha, first.repositories().getFirst().snapshotSha());
        assertEquals(secondSha, second.repositories().getFirst().snapshotSha());
        verify(git, times(2)).capture(eq(run), any(), any(), eq(branch));
        verify(git, times(3)).pushAndVerify(eq(run), any(), eq(firstSha), eq(branch));
        verify(audits, times(2)).save(argThat(event -> "failure_snapshot_captured".equals(event.getEventType())));
        verify(audits, times(2)).save(argThat(event -> "failure_snapshot_push_result".equals(event.getEventType())
                && event.getPayloadJson().contains("PUSHED")));
    }

    @Test
    void sameRequestKeyRecoversLostPushResponseWithoutReadingChangedFiles() throws Exception {
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("main"));
        String sha = "f".repeat(40);
        when(git.capture(eq(run), any(), any(), eq(branch))).thenReturn(new FailureSnapshotGitService.CaptureResult(null, sha));
        when(git.findPinnedSnapshot(eq(run), any(), any(), eq(branch))).thenReturn(Optional.of(
                new FailureSnapshotGitService.CaptureResult(null, sha)));
        when(git.pushAndVerify(eq(run), any(), eq(sha), eq(branch)))
                .thenReturn(new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.UNVERIFIED,
                        null, "FAILURE_SNAPSHOT_REMOTE_UNVERIFIED"))
                .thenReturn(new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.PUSHED, sha, null));
        String key = UUID.randomUUID().toString();
        var first = service.capture(run.getId(), key, "operator").snapshot();
        assertEquals(FailureSnapshotStatus.FAILED, first.status());
        var recovered = service.capture(run.getId(), key, "operator").snapshot();
        assertEquals(first.operationId(), recovered.operationId());
        assertEquals(FailureSnapshotStatus.SUCCEEDED, recovered.status());
        verify(git, times(1)).capture(eq(run), any(), any(), eq(branch));
        verify(git, times(2)).pushAndVerify(eq(run), any(), eq(sha), eq(branch));
        verify(audits, times(1)).save(argThat(event -> "failure_snapshot_captured".equals(event.getEventType())));
        verify(audits, times(1)).save(argThat(event -> "failure_snapshot_push_result".equals(event.getEventType())
                && event.getPayloadJson().contains("PUSHED")));
    }

    @Test
    void interruptedPendingOperationWithoutPinCannotRecaptureWithSameKey() throws Exception {
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("main"));
        String key = UUID.randomUUID().toString();
        FailureSnapshotOperationEntity existing = operation(key, "PENDING", null);
        operations.createIfAbsent(existing);
        var result = service.capture(run.getId(), key, "operator").snapshot();
        assertEquals(existing.getId(), result.operationId());
        assertEquals(FailureSnapshotStatus.FAILED, result.status());
        assertEquals("CAPTURE_INTERRUPTED", result.repositories().getFirst().errorCode());
        verify(git, never()).capture(any(), any(), any(), any());
        verifyNoInteractions(audits);
    }

    @Test
    void recoveredPendingPinProducesOneCaptureAuditAndVerifiedPushAudit() throws Exception {
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("main"));
        String sha = "1".repeat(40), key = UUID.randomUUID().toString();
        FailureSnapshotOperationEntity existing = operation(key, "CAPTURING", null);
        operations.createIfAbsent(existing);
        when(git.findPinnedSnapshot(eq(run), any(), eq(existing.getId()), eq(branch)))
                .thenReturn(Optional.of(new FailureSnapshotGitService.CaptureResult(null, sha)));
        when(git.pushAndVerify(eq(run), any(), eq(sha), eq(branch)))
                .thenReturn(new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.PUSHED, sha, null));
        service.capture(run.getId(), key, "operator");
        service.capture(run.getId(), key, "operator");
        verify(git, never()).capture(any(), any(), any(), any());
        verify(audits, times(1)).save(argThat(event -> "failure_snapshot_captured".equals(event.getEventType())));
        verify(audits, times(1)).save(argThat(event -> "failure_snapshot_push_result".equals(event.getEventType())
                && event.getPayloadJson().contains("PUSHED")));
    }

    @Test
    void newRequestReconcilesMatchingInterruptedPinBeforeOwningCapture() throws Exception {
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("main"));
        String sha = "4".repeat(40), newSha = "5".repeat(40);
        FailureSnapshotOperationEntity existing = operation(UUID.randomUUID().toString(), "CAPTURING", null);
        operations.createIfAbsent(existing);
        when(git.findPinnedSnapshot(eq(run), any(), eq(existing.getId()), eq(branch)))
                .thenReturn(Optional.of(new FailureSnapshotGitService.CaptureResult(null, sha)));
        when(git.compareCurrentTree(eq(run), any(), eq(sha))).thenReturn(
                new FailureSnapshotGitService.CurrentTreeComparison(false, true));
        when(git.pushAndVerify(eq(run), any(), eq(sha), eq(branch))).thenReturn(
                new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.PUSHED, sha, null));
        when(git.capture(eq(run), any(), any(), eq(branch))).thenReturn(
                new FailureSnapshotGitService.CaptureResult(null, newSha));
        when(git.pushAndVerify(eq(run), any(), eq(newSha), eq(branch))).thenReturn(
                new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.PUSHED, newSha, null));

        var outcome = service.capture(run.getId(), UUID.randomUUID().toString(), "operator");

        assertEquals(CaptureFailureSnapshotOutcome.Kind.PROCESSED, outcome.kind());
        assertNotEquals(existing.getId(), outcome.snapshot().operationId());
        assertEquals(FailureSnapshotStatus.SUCCEEDED, outcome.snapshot().status());
        assertEquals(2, operations.size());
        verify(git, times(1)).capture(eq(run), any(), any(), eq(branch));
        verify(git, never()).compareCurrentTree(eq(run), any(), eq(sha));
    }

    @Test
    void newRequestReconcilesOlderUnresolvedPinBeforeAnotherCapture() throws Exception {
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("main"));
        FailureSnapshotOperationEntity older = operation(UUID.randomUUID().toString(), "CAPTURED", "2".repeat(40));
        operations.createIfAbsent(older);
        String nextSha = "3".repeat(40);
        when(git.capture(eq(run), any(), any(), eq(branch))).thenReturn(new FailureSnapshotGitService.CaptureResult(null, nextSha));
        when(git.pushAndVerify(eq(run), any(), eq(nextSha), eq(branch)))
                .thenReturn(new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.PUSHED,
                        nextSha, null));
        service.capture(run.getId(), UUID.randomUUID().toString(), "operator");
        assertFalse(older.isHasUnresolvedLocalSnapshot());
        Map<String, Object> prior = json.parseMap(older.getRepositoryStatesJson());
        assertEquals("LOCAL_SNAPSHOT_MISSING", ((Map<?, ?>) prior.get("main")).get("error_code"));
    }

    private FailureSnapshotOperationEntity operation(String key, String status, String sha) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("status", status);
        entry.put("source_head_sha", null);
        entry.put("snapshot_sha", sha);
        entry.put("remote_sha", null);
        entry.put("push_status", null);
        entry.put("error_code", null);
        String states = json.toJson(Map.of("main", entry));
        return FailureSnapshotOperationEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .requestKey(key).branchName("failure/" + run.getId()).requestedBy("operator")
                .status(FailureSnapshotStatus.PENDING).repositoryStatesJson(states)
                .hasUnresolvedLocalSnapshot(true).createdAt(Instant.now()).updatedAt(Instant.now()).build();
    }

    private static RunRepositoryEntity binding(UUID runId, String alias) {
        return RunRepositoryEntity.builder().id(UUID.randomUUID()).runId(runId).alias(alias)
                .repoUrl("https://example.test/" + alias + ".git").targetBranch("main")
                .workBranch("work").createdAt(Instant.now()).updatedAt(Instant.now()).build();
    }

    private static final class MemoryOperations implements FailureSnapshotRepository {
        private final Map<UUID, FailureSnapshotOperationEntity> byId = new LinkedHashMap<>();

        private FailureSnapshotOperationEntity first() { return byId.values().iterator().next(); }
        private int size() { return byId.size(); }
        @Override public Optional<FailureSnapshotOperationEntity> findByRunIdAndRequestKey(UUID runId, String key) {
            return byId.values().stream().filter(value -> value.getRunId().equals(runId)
                    && value.getRequestKey().equals(key)).findFirst();
        }
        @Override public Optional<FailureSnapshotOperationEntity> findLatestByRunId(UUID runId) {
            return byId.values().stream().filter(value -> value.getRunId().equals(runId)).reduce((a, b) -> b);
        }
        @Override public Optional<FailureSnapshotOperationEntity> findLatestByRunIdAndBranchName(UUID runId, String branch) {
            return byId.values().stream().filter(op -> op.getRunId().equals(runId)
                    && op.getBranchName().equals(branch)).reduce((a, b) -> b);
        }
        @Override public Optional<FailureSnapshotOperationEntity> findByIdAndRunId(UUID id, UUID runId) {
            return Optional.ofNullable(byId.get(id)).filter(value -> value.getRunId().equals(runId));
        }
        @Override public FailureSnapshotOperationEntity createIfAbsent(FailureSnapshotOperationEntity operation) {
            return findByRunIdAndRequestKey(operation.getRunId(), operation.getRequestKey()).orElseGet(() -> {
                byId.put(operation.getId(), operation); return operation;
            });
        }
        @Override public FailureSnapshotOperationEntity createForLockedRun(FailureSnapshotOperationEntity operation) {
            return createIfAbsent(operation);
        }
        @Override public FailureSnapshotOperationEntity updateRepositoryState(UUID id, long version, String states,
                FailureSnapshotStatus status, boolean unresolved) {
            var operation = byId.get(id);
            assertEquals(version, operation.getResourceVersion());
            operation.setRepositoryStatesJson(states);
            operation.setStatus(status);
            operation.setHasUnresolvedLocalSnapshot(unresolved);
            operation.setResourceVersion(version + 1);
            return operation;
        }
        @Override public List<FailureSnapshotOperationEntity> findUnresolvedByRunId(UUID runId) {
            return byId.values().stream().filter(value -> value.getRunId().equals(runId)
                    && value.isHasUnresolvedLocalSnapshot()).toList();
        }
    }
}
