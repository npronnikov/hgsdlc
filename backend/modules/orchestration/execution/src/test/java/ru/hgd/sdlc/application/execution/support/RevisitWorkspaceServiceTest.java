package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
    private AuditTxService audit;
    private RunEntity run;

    @BeforeEach
    void setUp() {
        nodeExecutionRepository = mock(ExecutionNodeExecutionRepository.class);
        runWorkspacePaths = mock(RunWorkspacePaths.class);
        runRepositoryWorkspaceService = mock(RunRepositoryWorkspaceService.class);
        audit = mock(AuditTxService.class);
        service = new RevisitWorkspaceService(
                nodeExecutionRepository,
                mock(RunGitCommandRunner.class),
                runWorkspacePaths,
                new JsonPayloads(new ObjectMapper()),
                audit,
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
    void inputReworkRestoreAuditJoinsCurrentTransactionWhileOtherRevisitKeepsIndependentAudit() {
        NodeExecutionEntity target = failedExecution("command");
        when(nodeExecutionRepository.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), "node-1"))
                .thenReturn(java.util.Optional.of(target));
        service.prepareInputGateRework(run, target.getId(), "node-1", false);
        Mockito.verify(audit).appendAuditInCurrentTransaction(Mockito.eq(run.getId()), Mockito.eq(target.getId()),
                Mockito.isNull(), Mockito.eq("revisit_workspace_restored"),
                Mockito.eq(ru.hgd.sdlc.domain.execution.ActorType.SYSTEM), Mockito.eq("runtime"), any());
        Mockito.verify(audit, Mockito.never()).appendAudit(any(), any(), any(), any(), any(), any(), any());
        Mockito.reset(audit);
        service.prepareRevisit(run, target.getId(), "node-1", false);
        Mockito.verify(audit).appendAudit(Mockito.eq(run.getId()), Mockito.eq(target.getId()), Mockito.isNull(),
                Mockito.eq("revisit_workspace_restored"), Mockito.eq(ru.hgd.sdlc.domain.execution.ActorType.SYSTEM),
                Mockito.eq("runtime"), any());
        Mockito.verify(audit, Mockito.never()).appendAuditInCurrentTransaction(any(), any(), any(), any(), any(), any(), any());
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

    private CommandResult execute(Path root, List<String> command) throws Exception {
        var process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
        String stdout = new String(process.getInputStream().readAllBytes());
        int exitCode = process.waitFor();
        return new CommandResult(exitCode, exitCode == 0 ? stdout : "", exitCode == 0 ? "" : stdout, "", "");
    }

    private String git(Path root, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        var result = execute(root, command);
        assertEquals(0, result.exitCode(), result.stderr());
        return result.stdout().trim();
    }

    private NodeExecutionEntity checkpoint(String... aliases) throws Exception {
        run.setCheckpointMode("PER_ATTEMPT");
        var target = failedExecution("ai");
        target.setCurrentLine(true);
        var repositories = new ArrayList<RunRepositoryWorkspace>();
        var evidence = new ArrayList<Map<String, String>>();
        for (String alias : aliases) {
            Path root = Files.createDirectory(tempDir.resolve(alias));
            String branch = "run/" + alias;
            git(root, "init", "-b", branch);
            git(root, "config", "user.name", "Test");
            git(root, "config", "user.email", "test@example.org");
            git(root, "config", "commit.gpgsign", "false");
            Files.writeString(root.resolve("file"), "base");
            git(root, "add", "file");
            git(root, "commit", "-m", "base");
            String base = git(root, "rev-parse", "HEAD");
            repositories.add(new RunRepositoryWorkspace(run.getId(), alias, root, "", "main", branch, base));
            String ref = CheckpointRefs.forExecution(run, target, alias);
            Files.writeString(root.resolve("file"), "checkpoint");
            git(root, "add", "file");
            String sha = git(root, "commit-tree", git(root, "write-tree"), "-p", base, "-m", "snapshot");
            git(root, "update-ref", ref, sha);
            evidence.add(Map.of("alias", alias, "pre_attempt_sha", sha, "checkpoint_ref", ref));
            if (alias.equals(aliases[0])) {
                target.setCheckpointRef(ref);
                target.setPreAttemptSha(sha);
            }
        }
        when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(repositories);
        var events = mock(ExecutionAuditEventRepository.class);
        var event = mock(AuditEventEntity.class);
        var mapper = new ObjectMapper();
        when(event.getPayloadJson()).thenReturn(mapper.writeValueAsString(Map.of("repositories", evidence)));
        when(events.findByRunIdAndEventTypeInAndNodeExecutionIdInOrderBySequenceNoAsc(any(), any(), any()))
                .thenReturn(List.of(event));
        when(nodeExecutionRepository.findByIdAndRunId(target.getId(), run.getId()))
                .thenReturn(java.util.Optional.of(target));
        var line = mock(CurrentRunLineService.class);
        when(line.latestActiveSucceeded(run.getId(), target.getNodeId())).thenReturn(java.util.Optional.of(target));
        var runner = mock(RunGitCommandRunner.class);
        when(runner.readCheckpointCommit(any(), any())).thenAnswer(call ->
                execute(call.getArgument(0), List.of("git", "rev-parse", "--verify", call.getArgument(1) + "^{commit}")));
        when(runner.readWorkBranch(any())).thenAnswer(call ->
                execute(call.getArgument(0), List.of("git", "rev-parse", "--abbrev-ref", "HEAD")));
        when(runner.runGitCommand(any(), any(), any(), any(), any()))
                .thenAnswer(call -> execute(call.getArgument(2), call.getArgument(1)));
        service = new RevisitWorkspaceService(nodeExecutionRepository, runner, runWorkspacePaths,
                new JsonPayloads(mapper), audit, runRepositoryWorkspaceService, line, events);
        return target;
    }

    @Test
    void reworkRestoresFeatureAndDetachedRepositories() throws Exception {
        var target = checkpoint("code", "spec");
        target.setStatus(NodeExecutionStatus.SUCCEEDED);
        Path code = tempDir.resolve("code");
        Path spec = tempDir.resolve("spec");
        git(code, "switch", "-c", "feature/task");
        git(code, "commit", "-m", "feature");
        String feature = git(code, "rev-parse", "HEAD");
        Files.writeString(code.resolve("file"), "dirty");
        git(spec, "checkout", "--detach", CheckpointRefs.forExecution(run, target, "spec"));

        service.apply(run, UUID.randomUUID(), target.getNodeId(), false);

        assertEquals(feature, git(code, "rev-parse", "feature/task"));
        for (var repo : runRepositoryWorkspaceService.repositoriesForRun(run)) {
            assertEquals(repo.workBranch(), git(repo.root(), "branch", "--show-current"));
            assertEquals(repo.baseHeadSha(), git(repo.root(), "rev-parse", "HEAD"));
            String ref = CheckpointRefs.forExecution(run, target, repo.alias());
            git(repo.root(), "diff", "--exit-code", ref);
            git(repo.root(), "diff", "--cached", "--exit-code", ref);
            String actual = repo.root().equals(code) ? "feature/task" : "HEAD";
            Mockito.verify(audit).appendAudit(Mockito.eq(run.getId()), Mockito.eq(target.getId()), Mockito.isNull(),
                    Mockito.eq("revisit_work_branch_restored"), any(), Mockito.eq("runtime"),
                    Mockito.eq(Map.of("alias", repo.alias(), "expected", repo.workBranch(), "actual", actual)));
        }
    }

    @Test
    void missingWorkBranchIsCreatedFromOriginTarget() throws Exception {
        var target = checkpoint("code");
        Path root = tempDir.resolve("code");
        git(root, "switch", "-c", "feature/task");
        git(root, "branch", "-D", "run/code");
        git(root, "update-ref", "refs/remotes/origin/main", "HEAD");
        git(root, "commit", "-m", "feature");

        service.verifyCheckpointForOptions(run, target.getId());
        assertEquals("feature/task", git(root, "branch", "--show-current"));
        service.restoreOwnedRetry(run, target.getId());

        assertEquals("run/code", git(root, "branch", "--show-current"));
        assertEquals(git(root, "rev-parse", "origin/main"), git(root, "rev-parse", "HEAD"));
        assertEquals("checkpoint", Files.readString(root.resolve("file")));
    }

    @Test
    void missingBranchSourceFailsBeforeFirstRepositoryChanges() throws Exception {
        var target = checkpoint("code", "spec");
        Path spec = tempDir.resolve("spec");
        git(spec, "switch", "--detach");
        git(spec, "branch", "-D", "run/spec");
        Files.writeString(tempDir.resolve("code/file"), "untouched");

        var failure = assertThrows(NodeFailureException.class, () -> service.rollbackFailedExecution(run, target.getId()));

        assertEquals("REVISIT_WORKSPACE_RESET_FAILED", failure.getErrorCode());
        assertEquals("branch_not_found", failure.getDetails().get("reason"));
        assertEquals("spec", failure.getDetails().get("alias"));
        assertEquals("untouched", Files.readString(tempDir.resolve("code/file")));
        Mockito.verifyNoInteractions(audit);
    }

    @Test
    void branchInOtherWorktreeReportsCheckoutErrorWithoutSuccessAudit() throws Exception {
        var target = checkpoint("code");
        Path root = tempDir.resolve("code");
        git(root, "switch", "-c", "feature/task");
        git(root, "worktree", "add", tempDir.resolve("other").toString(), "run/code");

        var failure = assertThrows(NodeFailureException.class, () -> service.rollbackFailedExecution(run, target.getId()));

        assertEquals("REVISIT_WORKSPACE_RESET_FAILED", failure.getErrorCode());
        assertTrue(failure.getDetails().get("stderr").toString().contains("run/code"));
        assertEquals("feature/task", git(root, "branch", "--show-current"));
        Mockito.verifyNoInteractions(audit);
    }

    @Test
    void retryOnWorkBranchSkipsBranchAudit() throws Exception {
        var target = checkpoint("code");
        Path root = tempDir.resolve("code");
        Files.writeString(root.resolve("file"), "dirty");

        service.rollbackFailedExecution(run, target.getId());

        assertEquals("checkpoint", Files.readString(root.resolve("file")));
        Mockito.verify(audit, Mockito.never()).appendAudit(any(), any(), any(),
                Mockito.eq("revisit_work_branch_restored"), any(), any(), any());
    }

    @Test
    void keepChangesRetainsBranchGuardAndLocalEdits() throws Exception {
        var target = checkpoint("code");
        Path root = tempDir.resolve("code");
        git(root, "switch", "-c", "feature/task");
        Files.writeString(root.resolve("file"), "dirty");
        String index = git(root, "write-tree");

        target.setStatus(NodeExecutionStatus.SUCCEEDED);
        assertThrows(NodeFailureException.class, () -> service.apply(run, UUID.randomUUID(), target.getNodeId(), true));

        assertEquals("feature/task", git(root, "branch", "--show-current"));
        assertEquals("dirty", Files.readString(root.resolve("file")));
        assertEquals(index, git(root, "write-tree"));
        Mockito.verifyNoInteractions(audit);
    }
}
