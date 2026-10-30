package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.service.FailureSnapshotService;
import ru.hgd.sdlc.application.execution.service.FailureSnapshotTxService;
import ru.hgd.sdlc.application.execution.support.FailureSnapshotGitService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunGitCommandRunner;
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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FailureSnapshotServiceTest {
    @TempDir Path temporary;

    private final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    private final RunRepositoryRepository bindings = mock(RunRepositoryRepository.class);
    private final FailureSnapshotGitService git = mock(FailureSnapshotGitService.class);
    private final RunGitCommandRunner gitRunner = mock(RunGitCommandRunner.class);
    private final RunWorkspacePaths paths = mock(RunWorkspacePaths.class);
    private final WorkspacePort workspace = mock(WorkspacePort.class);
    private final ExecutionAuditEventRepository audits = mock(ExecutionAuditEventRepository.class);
    private final JsonPayloads json = new JsonPayloads(new ObjectMapper());
    private final MemoryOperations operations = new MemoryOperations();
    private FailureSnapshotService service;
    private RunEntity run;
    private RunRepositoryEntity main;

    @BeforeEach
    void setUp() throws Exception {
        UUID runId = UUID.randomUUID();
        Path runRoot = Files.createDirectory(temporary.resolve(runId.toString()));
        run = RunEntity.builder().id(runId).projectId(UUID.randomUUID()).status(RunStatus.FAILED)
                .publishMode(RunPublishMode.BRANCH).publishStatus(RunPublishStatus.SUCCEEDED)
                .currentNodeId("node").errorCode("UNKNOWN_ERROR").debugMode(true)
                .workspaceRoot(runRoot.toString()).build();
        main = binding(runId, "main");
        when(runs.findById(runId)).thenAnswer(invocation -> Optional.of(run));
        when(bindings.findByRunIdOrderBySelectionOrderAscAliasAsc(runId)).thenAnswer(invocation -> List.of(main));
        when(paths.resolveRunWorkspaceRoot(run)).thenReturn(runRoot);
        when(workspace.isDirectory(runRoot)).thenReturn(true);
        when(audits.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(gitRunner.runGitCommand(eq(runId), anyList(), any(), anyMap(), anyInt(), any(), any()))
                .thenAnswer(invocation -> {
                    List<?> command = invocation.getArgument(1);
                    if (command.contains("--show-toplevel")) {
                        return new CommandResult(0, invocation.<Path>getArgument(2).toString() + "\n", "", "", "");
                    }
                    return new CommandResult(0, "true\n", "", "", "");
                });
        service = new FailureSnapshotService(runs, bindings, operations, git,
                new FailureSnapshotTxService(operations, audits, json), new RunWorkflowLockService(),
                paths, workspace, gitRunner, json);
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
        when(workspace.isDirectory(any())).thenReturn(false);
        assertFalse(service.isAvailable(run, List.of(main)));
        verify(workspace).isDirectory(any());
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
        when(git.capture(eq(run), any(), any())).thenAnswer(invocation -> {
            String alias = invocation.<ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace>getArgument(1).alias();
            return new FailureSnapshotGitService.CaptureResult(null, alias.equals("main") ? firstSha : secondSha);
        });
        when(git.pushAndVerify(eq(run), any(), anyString())).thenAnswer(invocation -> {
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
        var result = service.capture(run.getId(), UUID.randomUUID().toString(), "operator");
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
        when(git.capture(eq(run), any(), any())).thenReturn(new FailureSnapshotGitService.CaptureResult(null, sha));
        when(git.findPinnedSnapshot(eq(run), any(), any()))
                .thenThrow(new FailureSnapshotGitService.SnapshotException("FAILURE_SNAPSHOT_REMOTE_UNVERIFIED", "offline"));
        when(git.findPinnedSnapshotLocally(eq(run), any(), any())).thenReturn(Optional.of(
                new FailureSnapshotGitService.CaptureResult(null, sha)));
        when(git.pushAndVerify(eq(run), any(), eq(sha)))
                .thenReturn(new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.UNVERIFIED,
                        null, "FAILURE_SNAPSHOT_REMOTE_UNVERIFIED"))
                .thenReturn(new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.PUSHED, sha, null));
        String key = UUID.randomUUID().toString();
        var first = service.capture(run.getId(), key, "operator");
        assertEquals(FailureSnapshotStatus.FAILED, first.status());
        run.setStatus(RunStatus.RUNNING);
        var second = service.retryPush(run.getId(), first.operationId(), "operator");
        assertEquals(FailureSnapshotStatus.SUCCEEDED, second.status());
        assertEquals(sha, second.repositories().getFirst().snapshotSha());
        service.capture(run.getId(), key, "operator");
        verify(git, times(1)).capture(eq(run), any(), any());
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
        try {
            when(gitRunner.runGitCommand(eq(run.getId()), argThat(command -> command.contains("--show-toplevel")),
                    eq(alias), anyMap(), anyInt(), any(), any()))
                    .thenReturn(new CommandResult(0, alias.getParent() + "\n", "", "", ""));
        } catch (java.io.IOException ex) {
            fail(ex);
        }
        assertThrows(ConflictException.class, () -> service.capture(run.getId(), UUID.randomUUID().toString(), "operator"));
        verify(git, never()).capture(any(), any(), any());
        verify(git, never()).pushAndVerify(any(), any(), anyString());
    }

    @Test
    void newKeyCreatesAnotherOperationAfterLaterFailure() throws Exception {
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("main"));
        String firstSha = "d".repeat(40), secondSha = "e".repeat(40);
        java.util.concurrent.atomic.AtomicInteger captureCount = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger firstPushCount = new java.util.concurrent.atomic.AtomicInteger();
        when(git.capture(eq(run), any(), any()))
                .thenAnswer(invocation -> {
                    if (captureCount.incrementAndGet() == 1) {
                        return new FailureSnapshotGitService.CaptureResult(null, firstSha);
                    }
                    assertEquals(2, firstPushCount.get(),
                            "older pinned operation must be retried before a new capture");
                    return new FailureSnapshotGitService.CaptureResult(null, secondSha);
                });
        when(git.pushAndVerify(eq(run), any(), anyString())).thenAnswer(invocation -> {
            String sha = invocation.getArgument(2);
            if (sha.equals(firstSha) && firstPushCount.incrementAndGet() <= 2) {
                return new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.UNVERIFIED,
                        null, "FAILURE_SNAPSHOT_REMOTE_UNVERIFIED");
            }
            return new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.PUSHED, sha, null);
        });
        var first = service.capture(run.getId(), UUID.randomUUID().toString(), "operator");
        assertEquals(FailureSnapshotStatus.FAILED, first.status());
        when(git.findPinnedSnapshot(eq(run), any(), eq(first.operationId())))
                .thenReturn(Optional.of(new FailureSnapshotGitService.CaptureResult(null, firstSha)));
        run.setStatus(RunStatus.RUNNING);
        run.setStatus(RunStatus.FAILED);
        var second = service.capture(run.getId(), UUID.randomUUID().toString(), "operator");
        assertEquals(FailureSnapshotStatus.SUCCEEDED, operations.first().getStatus(),
                "later verified descendant must close the older operation");
        assertNotEquals(first.operationId(), second.operationId());
        assertEquals(firstSha, first.repositories().getFirst().snapshotSha());
        assertEquals(secondSha, second.repositories().getFirst().snapshotSha());
        verify(git, times(2)).capture(eq(run), any(), any());
        verify(git, times(3)).pushAndVerify(eq(run), any(), eq(firstSha));
        verify(audits, times(2)).save(argThat(event -> "failure_snapshot_captured".equals(event.getEventType())));
        verify(audits, times(2)).save(argThat(event -> "failure_snapshot_push_result".equals(event.getEventType())
                && event.getPayloadJson().contains("PUSHED")));
    }

    @Test
    void sameRequestKeyRecoversLostPushResponseWithoutReadingChangedFiles() throws Exception {
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("main"));
        String sha = "f".repeat(40);
        when(git.capture(eq(run), any(), any())).thenReturn(new FailureSnapshotGitService.CaptureResult(null, sha));
        when(git.findPinnedSnapshot(eq(run), any(), any())).thenReturn(Optional.of(
                new FailureSnapshotGitService.CaptureResult(null, sha)));
        when(git.pushAndVerify(eq(run), any(), eq(sha)))
                .thenReturn(new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.UNVERIFIED,
                        null, "FAILURE_SNAPSHOT_REMOTE_UNVERIFIED"))
                .thenReturn(new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.PUSHED, sha, null));
        String key = UUID.randomUUID().toString();
        var first = service.capture(run.getId(), key, "operator");
        assertEquals(FailureSnapshotStatus.FAILED, first.status());
        var recovered = service.capture(run.getId(), key, "operator");
        assertEquals(first.operationId(), recovered.operationId());
        assertEquals(FailureSnapshotStatus.SUCCEEDED, recovered.status());
        verify(git, times(1)).capture(eq(run), any(), any());
        verify(git, times(2)).pushAndVerify(eq(run), any(), eq(sha));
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
        var result = service.capture(run.getId(), key, "operator");
        assertEquals(existing.getId(), result.operationId());
        assertEquals(FailureSnapshotStatus.FAILED, result.status());
        assertEquals("CAPTURE_INTERRUPTED", result.repositories().getFirst().errorCode());
        verify(git, never()).capture(any(), any(), any());
        verifyNoInteractions(audits);
    }

    @Test
    void recoveredPendingPinProducesOneCaptureAuditAndVerifiedPushAudit() throws Exception {
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("main"));
        String sha = "1".repeat(40), key = UUID.randomUUID().toString();
        FailureSnapshotOperationEntity existing = operation(key, "CAPTURING", null);
        operations.createIfAbsent(existing);
        when(git.findPinnedSnapshot(eq(run), any(), eq(existing.getId())))
                .thenReturn(Optional.of(new FailureSnapshotGitService.CaptureResult(null, sha)));
        when(git.pushAndVerify(eq(run), any(), eq(sha)))
                .thenReturn(new FailureSnapshotGitService.PushOutcome(FailureSnapshotGitService.PushStatus.PUSHED, sha, null));
        service.capture(run.getId(), key, "operator");
        service.capture(run.getId(), key, "operator");
        verify(git, never()).capture(any(), any(), any());
        verify(audits, times(1)).save(argThat(event -> "failure_snapshot_captured".equals(event.getEventType())));
        verify(audits, times(1)).save(argThat(event -> "failure_snapshot_push_result".equals(event.getEventType())
                && event.getPayloadJson().contains("PUSHED")));
    }

    @Test
    void newRequestReconcilesOlderUnresolvedPinBeforeAnotherCapture() throws Exception {
        Files.createDirectory(temporary.resolve(run.getId().toString()).resolve("main"));
        FailureSnapshotOperationEntity older = operation(UUID.randomUUID().toString(), "CAPTURED", "2".repeat(40));
        operations.createIfAbsent(older);
        String nextSha = "3".repeat(40);
        when(git.capture(eq(run), any(), any())).thenReturn(new FailureSnapshotGitService.CaptureResult(null, nextSha));
        when(git.pushAndVerify(eq(run), any(), eq(nextSha)))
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
        @Override public Optional<FailureSnapshotOperationEntity> findByRunIdAndRequestKey(UUID runId, String key) {
            return byId.values().stream().filter(value -> value.getRunId().equals(runId)
                    && value.getRequestKey().equals(key)).findFirst();
        }
        @Override public Optional<FailureSnapshotOperationEntity> findLatestByRunId(UUID runId) {
            return byId.values().stream().filter(value -> value.getRunId().equals(runId)).reduce((a, b) -> b);
        }
        @Override public Optional<FailureSnapshotOperationEntity> findByIdAndRunId(UUID id, UUID runId) {
            return Optional.ofNullable(byId.get(id)).filter(value -> value.getRunId().equals(runId));
        }
        @Override public FailureSnapshotOperationEntity createIfAbsent(FailureSnapshotOperationEntity operation) {
            return findByRunIdAndRequestKey(operation.getRunId(), operation.getRequestKey()).orElseGet(() -> {
                byId.put(operation.getId(), operation); return operation;
            });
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
