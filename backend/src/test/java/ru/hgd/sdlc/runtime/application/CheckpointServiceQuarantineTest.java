package ru.hgd.sdlc.runtime.application;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultProcessExecutionAdapter;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.AgentWorkspaceQuarantineService;
import ru.hgd.sdlc.application.execution.support.CheckpointService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunGitCommandRunner;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.verifyNoInteractions;

class CheckpointServiceQuarantineTest {

    @Test
    void checkpointSnapshotUsesProjectViewWithoutQuarantinePreparation() throws Exception {
        Path repo = Files.createTempDirectory("checkpoint-project-view");
        git(repo, "init");
        git(repo, "config", "user.name", "Tester");
        git(repo, "config", "user.email", "tester@example.com");
        Files.createDirectories(repo.resolve(".qwen"));
        Files.writeString(repo.resolve(".qwen/settings.json"), "{\"mode\":\"project\"}\n", StandardCharsets.UTF_8);
        git(repo, "add", ".");
        git(repo, "commit", "-m", "seed");

        SettingsService settingsService = runtimeSettingsService();
        AgentWorkspaceQuarantineService quarantineService = Mockito.mock(AgentWorkspaceQuarantineService.class);
        RunEntity run = run(repo);
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        Mockito.when(runRepository.findById(run.getId())).thenReturn(Optional.of(run));
        RunWorkspacePaths runWorkspacePaths = new RunWorkspacePaths(settingsService, new WorkspaceFs(new ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter()));
        CheckpointService service = new CheckpointService(
                new RunGitCommandRunner(new DefaultProcessExecutionAdapter(runRepository), settingsService),
                Mockito.mock(NodeExecutionTxService.class),
                Mockito.mock(AuditTxService.class),
                runWorkspacePaths,
                settingsService,
                () -> Instant.parse("2026-06-25T12:00:00Z"),
                new JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper())
        );

        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(run.getId())
                .nodeId("draft")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.parse("2026-06-25T12:00:00Z"))
                .build();

        service.takePreAttemptCheckpoint(run, execution);

        verifyNoInteractions(quarantineService);
    }

    @Test
    void checkpointSnapshotCapturesProjectOwnedAgentFilesFromProjectView() throws Exception {
        Path repo = Files.createTempDirectory("checkpoint-project-owned");
        git(repo, "init");
        git(repo, "config", "user.name", "Tester");
        git(repo, "config", "user.email", "tester@example.com");
        Files.createDirectories(repo.resolve(".qwen"));
        Files.writeString(repo.resolve(".qwen/settings.json"), "{\"mode\":\"project\"}\n", StandardCharsets.UTF_8);
        git(repo, "add", ".");
        git(repo, "commit", "-m", "seed");

        SettingsService settingsService = runtimeSettingsService();
        RunEntity run = run(repo);

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        Mockito.when(runRepository.findById(run.getId())).thenReturn(Optional.of(run));
        RunWorkspacePaths runWorkspacePaths = new RunWorkspacePaths(settingsService, new WorkspaceFs(new ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter()));
        CheckpointService service = new CheckpointService(
                new RunGitCommandRunner(new DefaultProcessExecutionAdapter(runRepository), settingsService),
                Mockito.mock(NodeExecutionTxService.class),
                Mockito.mock(AuditTxService.class),
                runWorkspacePaths,
                settingsService,
                () -> Instant.parse("2026-06-25T12:00:00Z"),
                new JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper())
        );

        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(run.getId())
                .nodeId("draft")
                .nodeKind("ai")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.parse("2026-06-25T12:00:00Z"))
                .build();

        service.takePreAttemptCheckpoint(run, execution);

        String ref = "refs/hgdlc/checkpoints/" + run.getId() + "/draft/base";
        String tree = gitOutput(repo, "ls-tree", "-r", "--name-only", ref);
        org.junit.jupiter.api.Assertions.assertTrue(tree.contains(".qwen/settings.json"));
    }

    private SettingsService runtimeSettingsService() {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        SettingsService.RuntimeSettings runtimeSettings = Mockito.mock(SettingsService.RuntimeSettings.class);
        Mockito.when(settingsService.getAiTimeoutSeconds()).thenReturn(30);
        Mockito.when(settingsService.getRuntimeCodingAgent()).thenReturn("qwen");
        Mockito.when(settingsService.getRuntimeAgentRulesPolicy("qwen")).thenReturn("project_only");
        Mockito.when(settingsService.getRuntimeSettings()).thenReturn(runtimeSettings);
        Mockito.when(runtimeSettings.localGitUsername()).thenReturn("bot");
        Mockito.when(runtimeSettings.localGitEmail()).thenReturn("bot@example.com");
        return settingsService;
    }

    private RunEntity run(Path repo) {
        return RunEntity.builder()
                .id(UUID.randomUUID())
                .projectId(UUID.randomUUID())
                .workspaceRoot(repo.toString())
                .flowSnapshotJson("{\"coding_agent\":\"qwen\"}")
                .status(RunStatus.RUNNING)
                .currentNodeId("draft")
                .targetBranch("main")
                .flowCanonicalName("flow@1.0")
                .featureRequest("feature")
                .createdBy("tester")
                .createdAt(Instant.parse("2026-06-25T12:00:00Z"))
                .build();
    }

    private void git(Path repo, String... args) throws Exception {
        Process process = new ProcessBuilder(command(args)).directory(repo.toFile()).redirectErrorStream(true).start();
        int exitCode = process.waitFor();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (exitCode != 0) {
            throw new IOException(output);
        }
    }

    private String gitOutput(Path repo, String... args) throws Exception {
        Process process = new ProcessBuilder(command(args)).directory(repo.toFile()).redirectErrorStream(true).start();
        int exitCode = process.waitFor();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (exitCode != 0) {
            throw new IOException(output);
        }
        return output;
    }

    private List<String> command(String... args) {
        java.util.ArrayList<String> command = new java.util.ArrayList<>();
        command.add("git");
        command.addAll(List.of(args));
        return command;
    }
}
