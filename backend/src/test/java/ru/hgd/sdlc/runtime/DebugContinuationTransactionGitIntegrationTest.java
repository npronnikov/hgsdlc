package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.service.DebugContinuationTxService;
import ru.hgd.sdlc.application.execution.support.*;
import ru.hgd.sdlc.domain.execution.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest(classes = ru.hgd.sdlc.bootstrap.HgdSdlcApplication.class)
@ActiveProfiles("test")
class DebugContinuationTransactionGitIntegrationTest {
    @TempDir Path root;
    @Autowired ExecutionRunRepository runs;
    @Autowired ExecutionNodeExecutionRepository executions;
    @Autowired ExecutionAuditEventRepository audits;
    @Autowired NodeExecutionTxService nodeTx;
    @Autowired DebugContinuationTxService tx;

    @Test
    void secondRepoFailureKeepsOldLineThenFrozenRetryCommitsSameRun() throws Exception {
        UUID runId = UUID.randomUUID();
        Path main = root.resolve("main");
        Path other = root.resolve("other");
        String mainSha = init(main);
        String otherSha = init(other);
        RunEntity run = runs.save(RunEntity.builder().id(runId).projectId(UUID.randomUUID())
                .targetBranch("main").flowCanonicalName("flow").flowSnapshotJson("old snapshot")
                .debugFlowBaselineJson("{}").checkpointMode("PER_ATTEMPT")
                .launchSource(RunLaunchSource.FLOW_DEBUGGER).debugMode(true).workBranch("work")
                .currentNodeId("C").featureRequest("test").status(RunStatus.RUNNING)
                .createdBy("tester").createdAt(Instant.now()).publishStatus(RunPublishStatus.PENDING).build());
        NodeExecutionEntity first = nodeTx.createNodeExecution(runId, "A", "ai", 1);
        NodeExecutionEntity before = nodeTx.createNodeExecution(runId, "B", "ai", 1);
        NodeExecutionEntity anchor = nodeTx.createNodeExecution(runId, "A", "ai", 2);
        NodeExecutionEntity later = nodeTx.createNodeExecution(runId, "C", "command", 1);
        String mainRef = ref(runId, anchor.getId(), "main");
        String otherRef = ref(runId, anchor.getId(), "other");
        git(main, "git", "update-ref", mainRef, mainSha);
        git(other, "git", "update-ref", otherRef, otherSha);
        anchor.setPreAttemptSha(mainSha);
        anchor.setCheckpointRef(mainRef);
        executions.save(anchor);
        String auditPayload = new JsonPayloads(new ObjectMapper()).toJson(Map.of("repositories", List.of(
                Map.of("alias", "main", "pre_attempt_sha", mainSha, "checkpoint_ref", mainRef),
                Map.of("alias", "other", "pre_attempt_sha", otherSha, "checkpoint_ref", otherRef))));
        audits.save(AuditEventEntity.builder().id(UUID.randomUUID()).runId(runId).nodeExecutionId(anchor.getId())
                .eventType("checkpoint_created").eventTime(Instant.now()).actorType(ActorType.SYSTEM)
                .actorId("runtime").payloadJson(auditPayload).build());
        run.setStatus(RunStatus.FAILED);
        runs.save(run);
        Files.writeString(main.resolve("content.txt"), "dirty main");
        Files.writeString(other.resolve("content.txt"), "dirty other");

        RunRepositoryWorkspaceService repositories = mock(RunRepositoryWorkspaceService.class);
        when(repositories.repositoriesForRun(any())).thenReturn(List.of(
                new RunRepositoryWorkspace(runId, "main", main, null, "main", "work", mainSha),
                new RunRepositoryWorkspace(runId, "other", other, null, "main", "work", otherSha)));
        RunWorkspacePaths paths = mock(RunWorkspacePaths.class);
        when(paths.resolveRunWorkspaceRoot(any(RunEntity.class))).thenReturn(root);
        when(paths.resolveRunScopeRoot(root)).thenReturn(root.resolve(".hgsdlc"));
        AtomicBoolean failSecond = new AtomicBoolean(true);
        RunGitCommandRunner runner = mock(RunGitCommandRunner.class);
        doAnswer(invocation -> {
            @SuppressWarnings("unchecked") List<String> command = invocation.getArgument(1);
            Path directory = invocation.getArgument(2);
            if (directory.equals(other) && command.size() > 1 && "restore".equals(command.get(1))
                    && failSecond.getAndSet(false)) {
                return new CommandResult(1, "", "injected failure", "", "");
            }
            Process process = new ProcessBuilder(command).directory(directory.toFile()).start();
            String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            return new CommandResult(process.waitFor(), stdout, stderr, "", "");
        }).when(runner).runGitCommand(any(), anyList(), any(), any(), any());
        RevisitWorkspaceService workspace = new RevisitWorkspaceService(executions, runner, paths,
                new JsonPayloads(new ObjectMapper()), null, repositories, null, audits);
        RunEntity frozenRun = runs.findById(runId).orElseThrow();
        var checkpoint = workspace.verifyCheckpoint(frozenRun, anchor.getId());
        long version = frozenRun.getResourceVersion();
        JsonPayloads json = new JsonPayloads(new ObjectMapper());
        String body = json.toJson(Map.of("expected_run_resource_version", version));
        String payload = json.toJson(Map.of("checkpoint", checkpoint, "snapshotJson", "new snapshot",
                "requestBodyJson", body));
        DebugContinuationEntity intent = tx.prepare(runId, "same-key", anchor.getId(), 4, version, payload);
        tx.markRestoring(runId, intent.getId());

        assertThrows(RuntimeException.class, () -> workspace.restoreCheckpoint(frozenRun, checkpoint));
        tx.markNeedsRestore(runId, intent.getId());
        assertEquals(RunStatus.FAILED, runs.findById(runId).orElseThrow().getStatus());
        assertEquals("old snapshot", runs.findById(runId).orElseThrow().getFlowSnapshotJson());
        assertTrue(executions.findById(anchor.getId()).orElseThrow().getCurrentLine());
        assertEquals("before", Files.readString(main.resolve("content.txt")));
        assertEquals("dirty other", Files.readString(other.resolve("content.txt")));

        tx.markRestoring(runId, intent.getId());
        workspace.restoreCheckpoint(frozenRun, checkpoint);
        tx.commit(runId, intent.getId(), anchor.getId(), "tester");

        assertTrue(executions.findById(first.getId()).orElseThrow().getCurrentLine());
        assertTrue(executions.findById(before.getId()).orElseThrow().getCurrentLine());
        assertFalse(executions.findById(anchor.getId()).orElseThrow().getCurrentLine());
        assertFalse(executions.findById(later.getId()).orElseThrow().getCurrentLine());
        assertEquals("before", Files.readString(main.resolve("content.txt")));
        assertEquals("before", Files.readString(other.resolve("content.txt")));
        assertEquals(RunStatus.RUNNING, runs.findById(runId).orElseThrow().getStatus());
        assertEquals("new snapshot", runs.findById(runId).orElseThrow().getFlowSnapshotJson());
    }

    private String ref(UUID runId, UUID executionId, String alias) {
        return "refs/hgdlc/checkpoints/" + runId + "/A/" + alias + "/attempt-" + executionId;
    }

    private String init(Path repo) throws Exception {
        Files.createDirectories(repo);
        git(repo, "git", "init", "-b", "work");
        git(repo, "git", "config", "user.name", "Test");
        git(repo, "git", "config", "user.email", "test@example.com");
        Files.writeString(repo.resolve("content.txt"), "before");
        git(repo, "git", "add", ".");
        git(repo, "git", "commit", "-m", "checkpoint");
        return git(repo, "git", "rev-parse", "HEAD").trim();
    }

    private String git(Path repo, String... command) throws Exception {
        Process process = new ProcessBuilder(command).directory(repo.toFile()).start();
        String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        if (process.waitFor() != 0) throw new AssertionError(String.join(" ", command) + ": " + stderr);
        return stdout;
    }
}
