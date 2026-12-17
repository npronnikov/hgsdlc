package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.support.*;
import ru.hgd.sdlc.domain.execution.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DebugContinuationGitIntegrationTest {
    @TempDir Path root;

    @Test
    void frozenCheckpointRetriesAfterSecondRepositoryFailsWithoutDeletingRefs() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        Path main = root.resolve("main");
        Path other = root.resolve("other");
        String mainSha = init(main);
        String otherSha = init(other);
        String mainRef = ref(runId, executionId, "main");
        String otherRef = ref(runId, executionId, "other");
        git(main, "git", "update-ref", mainRef, mainSha);
        git(other, "git", "update-ref", otherRef, otherSha);
        Files.writeString(main.resolve("content.txt"), "dirty main");
        Files.writeString(other.resolve("content.txt"), "dirty other");
        Files.createDirectories(root.resolve(".hgsdlc"));
        Files.writeString(root.resolve(".hgsdlc/history.txt"), "history");

        RunEntity run = RunEntity.builder().id(runId).checkpointMode("PER_ATTEMPT").workBranch("work").build();
        NodeExecutionEntity attempt = NodeExecutionEntity.builder().id(executionId).runId(runId)
                .nodeId("A").nodeKind("ai").attemptNo(2).currentLine(true).status(NodeExecutionStatus.FAILED)
                .preAttemptSha(mainSha).checkpointRef(mainRef).build();
        ExecutionNodeExecutionRepository executions = mock(ExecutionNodeExecutionRepository.class);
        when(executions.findByIdAndRunId(executionId, runId)).thenReturn(Optional.of(attempt));
        RunRepositoryWorkspaceService repositories = mock(RunRepositoryWorkspaceService.class);
        when(repositories.repositoriesForRun(run)).thenReturn(List.of(
                new RunRepositoryWorkspace(runId, "main", main, null, "main", "work", mainSha),
                new RunRepositoryWorkspace(runId, "other", other, null, "main", "work", otherSha)));
        RunWorkspacePaths paths = mock(RunWorkspacePaths.class);
        when(paths.resolveRunWorkspaceRoot(run)).thenReturn(root);
        when(paths.resolveRunScopeRoot(root)).thenReturn(root.resolve(".hgsdlc"));
        JsonPayloads payloads = new JsonPayloads(new ObjectMapper());
        String auditPayload = payloads.toJson(Map.of("repositories", List.of(
                Map.of("alias", "main", "pre_attempt_sha", mainSha, "checkpoint_ref", mainRef),
                Map.of("alias", "other", "pre_attempt_sha", otherSha, "checkpoint_ref", otherRef))));
        ExecutionAuditEventRepository audits = mock(ExecutionAuditEventRepository.class);
        when(audits.findByRunIdAndEventTypeInAndNodeExecutionIdInOrderBySequenceNoAsc(
                runId, List.of("checkpoint_created", "checkpoint_loaded"), List.of(executionId))).thenReturn(List.of(AuditEventEntity.builder()
                .runId(runId).nodeExecutionId(executionId).eventType("checkpoint_created")
                .payloadJson(auditPayload).build()));
        AtomicBoolean failSecondRestore = new AtomicBoolean(true);
        RunGitCommandRunner runner = mock(RunGitCommandRunner.class);
        doAnswer(invocation -> {
            @SuppressWarnings("unchecked") List<String> command = invocation.getArgument(1);
            Path directory = invocation.getArgument(2);
            if (directory.equals(other) && command.size() > 1 && "restore".equals(command.get(1))
                    && failSecondRestore.getAndSet(false)) {
                return new CommandResult(1, "", "injected restore failure", "", "");
            }
            Process process = new ProcessBuilder(command).directory(directory.toFile()).start();
            String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            return new CommandResult(process.waitFor(), stdout, stderr, "", "");
        }).when(runner).runGitCommand(any(), anyList(), any(), any(), any());
        RevisitWorkspaceService workspace = new RevisitWorkspaceService(executions, runner, paths, payloads,
                null, repositories, null, audits);

        var frozen = workspace.verifyCheckpoint(run, executionId);
        assertThrows(RuntimeException.class, () -> workspace.restoreCheckpoint(run, frozen));
        assertEquals("before", Files.readString(main.resolve("content.txt")));
        assertEquals("dirty other", Files.readString(other.resolve("content.txt")));

        workspace.restoreCheckpoint(run, frozen);

        assertEquals("before", Files.readString(main.resolve("content.txt")));
        assertEquals("before", Files.readString(other.resolve("content.txt")));
        assertEquals("history", Files.readString(root.resolve(".hgsdlc/history.txt")));
        assertEquals(mainSha, git(main, "git", "rev-parse", mainRef).trim());
        assertEquals(otherSha, git(other, "git", "rev-parse", otherRef).trim());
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
