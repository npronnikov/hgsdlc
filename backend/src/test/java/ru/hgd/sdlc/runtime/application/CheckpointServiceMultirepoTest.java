package ru.hgd.sdlc.runtime.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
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
import java.time.Instant;
import java.util.List;
import java.util.UUID;

class CheckpointServiceMultirepoTest {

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
