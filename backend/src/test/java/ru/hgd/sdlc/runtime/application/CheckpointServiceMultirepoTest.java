package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.support.CheckpointService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunGitCommandRunner;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class CheckpointServiceMultirepoTest {

    @TempDir Path tempDir;

    @Test
    void perAttemptCheckpointsCaptureDistinctTreesInTwoRepositoriesWithoutChangingBranchOrIndex() throws Exception {
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).workspaceRoot(tempDir.toString())
                .targetBranch("main").workBranch("codex/test").checkpointMode("PER_ATTEMPT").build();
        List<RunRepositoryWorkspace> repositories = new ArrayList<>();
        for (String alias : List.of("main", "frontend")) {
            Path root = tempDir.resolve(alias);
            Files.createDirectories(root);
            git(root, "init", "-b", "codex/test");
            git(root, "config", "user.name", "bot");
            git(root, "config", "user.email", "bot@example.com");
            Files.writeString(root.resolve("tracked.txt"), "initial " + alias);
            git(root, "add", "tracked.txt");
            git(root, "commit", "-m", "initial");
            Files.writeString(root.resolve("tracked.txt"), "first " + alias);
            repositories.add(new RunRepositoryWorkspace(run.getId(), alias, root, null,
                    "main", "codex/test", git(root, "rev-parse", "HEAD")));
        }

        NodeExecutionTxService tx = Mockito.mock(NodeExecutionTxService.class);
        AuditTxService audit = Mockito.mock(AuditTxService.class);
        SettingsService settings = Mockito.mock(SettingsService.class);
        SettingsService.RuntimeSettings runtimeSettings = Mockito.mock(SettingsService.RuntimeSettings.class);
        Mockito.when(settings.getRuntimeSettings()).thenReturn(runtimeSettings);
        Mockito.when(runtimeSettings.localGitUsername()).thenReturn("bot");
        Mockito.when(runtimeSettings.localGitEmail()).thenReturn("bot@example.com");
        RunWorkspacePaths paths = Mockito.mock(RunWorkspacePaths.class);
        RunRepositoryWorkspaceService repositoryService = Mockito.mock(RunRepositoryWorkspaceService.class);
        Mockito.when(repositoryService.repositoriesForRun(run)).thenReturn(repositories);
        GitOperationProperties properties = gitProperties(30);
        RunGitCommandRunner runner = new RunGitCommandRunner(request -> {
            ProcessBuilder builder = new ProcessBuilder(request.command()).directory(request.workingDirectory().toFile());
            builder.environment().putAll(request.environment());
            Process process = builder.start();
            String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            int exitCode;
            try {
                exitCode = process.waitFor();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new java.io.IOException(ex);
            }
            return new ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionResult(
                    exitCode, stdout, stderr, request.stdoutPath().toString(), request.stderrPath().toString());
        }, properties);
        CheckpointService service = new CheckpointService(runner, tx, audit, paths, settings, properties,
                () -> Instant.parse("2026-07-11T12:00:00Z"), new JsonPayloads(new ObjectMapper()), repositoryService);

        NodeExecutionEntity first = execution(run, 1);
        NodeExecutionEntity second = execution(run, 2);
        Mockito.when(paths.resolveNodeExecutionRoot(run, first)).thenReturn(tempDir.resolve("operations/first"));
        Mockito.when(paths.resolveNodeExecutionRoot(run, second)).thenReturn(tempDir.resolve("operations/second"));
        Map<String, String> originalHeads = new java.util.HashMap<>();
        Map<String, String> originalIndexes = new java.util.HashMap<>();
        for (RunRepositoryWorkspace repository : repositories) {
            originalHeads.put(repository.alias(), git(repository.root(), "rev-parse", "HEAD"));
            originalIndexes.put(repository.alias(), git(repository.root(), "ls-files", "--stage"));
        }

        service.takePreAttemptCheckpoint(run, first);
        for (RunRepositoryWorkspace repository : repositories) {
            Path root = repository.root();
            Files.writeString(root.resolve("tracked.txt"), "second " + repository.alias());
            Files.writeString(root.resolve("new.txt"), "untracked " + repository.alias());
        }
        service.takePreAttemptCheckpoint(run, second);

        Map<String, String> firstShas = new java.util.HashMap<>();
        Map<String, String> secondShas = new java.util.HashMap<>();
        for (RunRepositoryWorkspace repository : repositories) {
            String alias = repository.alias();
            Path root = repository.root();
            String prefix = "refs/hgdlc/checkpoints/" + run.getId() + "/draft/" + alias + "/";
            String firstRef = prefix + "attempt-" + first.getId();
            String secondRef = prefix + "attempt-" + second.getId();
            String firstSha = git(root, "rev-parse", firstRef);
            String secondSha = git(root, "rev-parse", secondRef);
            firstShas.put(alias, firstSha);
            secondShas.put(alias, secondSha);
            assertNotEquals(firstSha, secondSha);
            assertEquals("first " + alias, git(root, "show", firstSha + ":tracked.txt"));
            assertEquals("second " + alias, git(root, "show", secondSha + ":tracked.txt"));
            assertEquals("untracked " + alias, git(root, "show", secondSha + ":new.txt"));
            assertFalse(git(root, "ls-tree", "--name-only", firstSha).contains("new.txt"));
            assertEquals(2, git(root, "for-each-ref", "--format=%(refname)", prefix).lines().count());
            assertEquals(originalHeads.get(alias), git(root, "rev-parse", "HEAD"));
            assertEquals("codex/test", git(root, "branch", "--show-current"));
            assertEquals(originalIndexes.get(alias), git(root, "ls-files", "--stage"));
        }

        service.takePreAttemptCheckpoint(run, second);
        for (RunRepositoryWorkspace repository : repositories) {
            String prefix = "refs/hgdlc/checkpoints/" + run.getId() + "/draft/" + repository.alias() + "/";
            assertEquals(2, git(repository.root(), "for-each-ref", "--format=%(refname)", prefix).lines().count());
            assertEquals(secondShas.get(repository.alias()), git(repository.root(), "rev-parse",
                    prefix + "attempt-" + second.getId()));
            assertEquals(originalHeads.get(repository.alias()), git(repository.root(), "rev-parse", "HEAD"));
            assertEquals(originalIndexes.get(repository.alias()), git(repository.root(), "ls-files", "--stage"));
        }
        String primaryRefPrefix = "refs/hgdlc/checkpoints/" + run.getId() + "/draft/main/attempt-";
        Mockito.verify(tx).markNodeExecutionPreAttempt(Mockito.eq(run.getId()), Mockito.eq(first.getId()),
                Mockito.eq(firstShas.get("main")), Mockito.eq(primaryRefPrefix + first.getId()), Mockito.any());
        Mockito.verify(tx, Mockito.times(2)).markNodeExecutionPreAttempt(Mockito.eq(run.getId()),
                Mockito.eq(second.getId()), Mockito.eq(secondShas.get("main")),
                Mockito.eq(primaryRefPrefix + second.getId()), Mockito.any());
        Mockito.verify(audit, Mockito.times(2)).appendAudit(Mockito.eq(run.getId()), Mockito.any(),
                Mockito.isNull(), Mockito.eq("checkpoint_created"), Mockito.eq(ActorType.SYSTEM),
                Mockito.eq("runtime"), Mockito.argThat(payload -> auditMatchesRepositories(payload, repositories)));
        Mockito.verify(audit).appendAudit(Mockito.eq(run.getId()), Mockito.eq(second.getId()),
                Mockito.isNull(), Mockito.eq("checkpoint_loaded"), Mockito.eq(ActorType.SYSTEM),
                Mockito.eq("runtime"), Mockito.argThat(payload -> auditMatchesRepositories(payload, repositories)));
    }

    @Test
    void checkpointCreatesPerRepoRefsAndOneAuditEvent() throws Exception {
        RunGitCommandRunner gitCommandRunner = Mockito.mock(RunGitCommandRunner.class);
        NodeExecutionTxService nodeExecutionTxService = Mockito.mock(NodeExecutionTxService.class);
        AuditTxService auditTxService = Mockito.mock(AuditTxService.class);
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        SettingsService.RuntimeSettings runtimeSettings = Mockito.mock(SettingsService.RuntimeSettings.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        JsonPayloads jsonPayloads = new JsonPayloads(new ObjectMapper());
        CheckpointService service = new CheckpointService(
                gitCommandRunner,
                nodeExecutionTxService,
                auditTxService,
                runWorkspacePaths,
                settingsService,
                gitProperties(30),
                () -> Instant.parse("2026-07-11T12:00:00Z"),
                jsonPayloads,
                runRepositoryWorkspaceService
        );

        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .workspaceRoot("/tmp/run")
                .targetBranch("main")
                .workBranch("codex/test")
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(run.getId())
                .nodeId("draft")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.parse("2026-07-11T12:00:00Z"))
                .build();
        RunRepositoryWorkspace main = repository(run, "main");
        RunRepositoryWorkspace frontend = repository(run, "frontend");

        Mockito.when(settingsService.getRuntimeSettings()).thenReturn(runtimeSettings);
        Mockito.when(runtimeSettings.localGitUsername()).thenReturn("bot");
        Mockito.when(runtimeSettings.localGitEmail()).thenReturn("bot@example.com");
        Mockito.when(runWorkspacePaths.resolveNodeExecutionRoot(run, execution)).thenReturn(Path.of("/tmp/run/.hgsdlc/nodes/draft/attempt-1"));
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(main, frontend));
        Mockito.when(gitCommandRunner.runGitCommand(
                        Mockito.eq(run.getId()),
                        Mockito.anyList(),
                        Mockito.any(),
                        Mockito.anyMap(),
                        Mockito.anyInt(),
                        Mockito.any(),
                        Mockito.any()))
                .thenAnswer(invocation -> resultFor(invocation.getArgument(1)));

        service.takePreAttemptCheckpoint(run, execution);

        Mockito.verify(nodeExecutionTxService).markNodeExecutionPreAttempt(
                Mockito.eq(run.getId()),
                Mockito.eq(execution.getId()),
                Mockito.anyString(),
                Mockito.eq("refs/hgdlc/checkpoints/" + run.getId() + "/draft/main/base"),
                Mockito.eq(Instant.parse("2026-07-11T12:00:00Z"))
        );
        Mockito.verify(auditTxService).appendAudit(
                Mockito.eq(run.getId()),
                Mockito.eq(execution.getId()),
                Mockito.isNull(),
                Mockito.eq("checkpoint_created"),
                Mockito.eq(ActorType.SYSTEM),
                Mockito.eq("runtime"),
                Mockito.argThat(payload -> ((List<?>) ((java.util.Map<?, ?>) payload).get("repositories")).size() == 2)
        );
    }

    private NodeExecutionEntity execution(RunEntity run, int attemptNo) {
        return NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeId("draft").nodeKind("ai").attemptNo(attemptNo)
                .status(NodeExecutionStatus.RUNNING).startedAt(Instant.parse("2026-07-11T12:00:00Z"))
                .build();
    }

    private boolean auditMatchesRepositories(Object rawPayload, List<RunRepositoryWorkspace> repositories) {
        if (!(rawPayload instanceof Map<?, ?> payload)) {
            return false;
        }
        Object value = payload.get("repositories");
        if (!(value instanceof List<?> entries) || entries.size() != repositories.size()) {
            return false;
        }
        java.util.Set<String> seenAliases = new java.util.HashSet<>();
        for (Object entry : entries) {
            if (!(entry instanceof Map<?, ?> details)) {
                return false;
            }
            if (!(details.get("alias") instanceof String alias) || !seenAliases.add(alias)
                    || !(details.get("checkpoint_ref") instanceof String checkpointRef)
                    || !(details.get("pre_attempt_sha") instanceof String checkpointSha)) {
                return false;
            }
            RunRepositoryWorkspace repository = repositories.stream()
                    .filter(item -> item.alias().equals(alias)).findFirst().orElse(null);
            if (repository == null || !checkpointSha.equals(git(repository.root(), "rev-parse", checkpointRef))) {
                return false;
            }
        }
        return seenAliases.equals(repositories.stream().map(RunRepositoryWorkspace::alias)
                .collect(java.util.stream.Collectors.toSet()));
    }

    private String git(Path root, String... args) {
        List<String> command = new ArrayList<>();
        command.add("git");
        command.addAll(List.of(args));
        try {
            Process process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            int exitCode = process.waitFor();
            assertEquals(0, exitCode, () -> String.join(" ", command) + " failed: " + output);
            return output;
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }

    private CommandResult resultFor(List<String> command) {
        if (command.contains("rev-parse") && command.contains("--is-inside-work-tree")) {
            return ok("true\n");
        }
        if (command.contains("rev-parse")) {
            return new CommandResult(1, "", "", "stdout", "stderr");
        }
        if (command.contains("write-tree")) {
            return ok("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\n");
        }
        if (command.contains("commit-tree")) {
            return ok("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb\n");
        }
        return ok("");
    }

    private CommandResult ok(String stdout) {
        return new CommandResult(0, stdout, "", "stdout", "stderr");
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

    private static GitOperationProperties gitProperties(int timeoutSeconds) {
        GitOperationProperties properties = new GitOperationProperties();
        properties.setTimeoutSeconds(timeoutSeconds);
        return properties;
    }
}
