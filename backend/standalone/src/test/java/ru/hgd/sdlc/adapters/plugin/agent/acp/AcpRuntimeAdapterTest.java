package ru.hgd.sdlc.adapters.plugin.agent.acp;

import ru.hgd.sdlc.application.execution.support.AcpRuntimeSnapshots;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses;
import ru.hgd.sdlc.application.execution.acp.AcpModelSelection;
import ru.hgd.sdlc.application.execution.acp.AcpSessionModels;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.mcp.AcpMcpServer;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.acp.AcpTurnResult;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

class AcpRuntimeAdapterTest {

    @TempDir
    Path tempDir;

    @Test
    void executeAskTurnStopsProcessWhenAcpRuntimeTimeoutCodeIsThrown() {
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        AcpProcessSettings settingsService = Mockito.mock(AcpProcessSettings.class);
        AcpRuntimeAdapter adapter = new AcpRuntimeAdapter(processManager, settingsService, new ObjectMapper());
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Process process = Mockito.mock(Process.class);
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).build();
        AcpRunProcess runProcess = new AcpRunProcess(
                runId,
                "codex",
                "codex --acp",
                process,
                connection,
                tempDir,
                Instant.parse("2026-07-16T00:00:00Z"),
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.parse("2026-07-16T00:00:01Z"))
        );
        Mockito.when(processManager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "codex", null)).thenReturn(runProcess);
        Mockito.when(connection.loadSession(Mockito.eq(tempDir), Mockito.eq("session-1"), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult("session-1", null));
        Mockito.when(settingsService.getAiTimeoutSeconds()).thenReturn(30);
        Mockito.when(connection.prompt(
                        Mockito.eq("session-1"),
                        Mockito.eq("question"),
                        Mockito.eq(AcpTurnPolicy.ASK_AGENT),
                        Mockito.any(AcpTurnListener.class),
                        Mockito.any(Duration.class)))
                .thenThrow(new AcpRuntimeException("ACP_TIMEOUT", "ACP call timed out"));

        AcpRuntimeException ex = Assertions.assertThrows(
                AcpRuntimeException.class,
                () -> adapter.executeAskTurn(new AcpRuntimePort.AskTurnRequest(
                        AcpRuntimeSnapshots.run(run),
                        UUID.randomUUID(),
                        "codex",
                        tempDir,
                        "question",
                        tempDir.resolve("stdout.log"),
                        null,
                        null,
                        "session-1"
                ), Mockito.mock(AcpTurnListener.class))
        );

        Assertions.assertEquals("ACP_TIMEOUT", ex.getErrorCode());
        Mockito.verify(processManager).stop(runId, "ACP ask timeout");
    }


    @Test
    void nodeTurnDumpsCapturedStderrToAgentStderrLog() throws Exception {
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        AcpRuntimeAdapter adapter = new AcpRuntimeAdapter(processManager, settingsService(), new ObjectMapper());
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).build();
        AcpRunProcess runProcess = runProcess(run, connection);
        Path stderrLog = tempDir.resolve("agent.stderr.log");
        Path promptPath = tempDir.resolve("agent.prompt.md");
        Files.writeString(promptPath, "do work");
        Mockito.when(processManager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "claude", stderrLog)).thenReturn(runProcess);
        Mockito.when(connection.newSession(Mockito.eq(tempDir), Mockito.eq(List.of()), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult("s1", null));
        Mockito.when(connection.prompt(
                        Mockito.eq("s1"),
                        Mockito.eq("do work"),
                        Mockito.eq(AcpTurnPolicy.AI_NODE),
                        Mockito.any(AcpTurnListener.class),
                        Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.PromptTurnResult("end_turn", "ok"));
        Mockito.when(connection.takeStderrTail()).thenReturn("fatal: agent crashed");

        AcpTurnResult result = adapter.executeNodeTurn(new AcpRuntimePort.NodeTurnRequest(
                AcpRuntimeSnapshots.run(run), null, null, "claude", tempDir, promptPath, tempDir.resolve("agent.stdout.log"), stderrLog,
                null, null, null, null, null, null, List.of(), List.of(), null));

        Assertions.assertEquals("ok", result.text());
        Assertions.assertEquals("fatal: agent crashed\n", Files.readString(stderrLog));
    }

    @Test
    void retryLoadsTheSameNodeServersInTheReplacementProcess() throws Exception {
        var manager = Mockito.mock(AcpProcessManager.class);
        var properties = new AcpSessionResumeProperties();
        properties.setInitialBackoff(Duration.ZERO);
        properties.setMaxAttempts(2);
        var adapter = new AcpRuntimeAdapter(manager, settingsService(), new ObjectMapper(), properties);
        var first = Mockito.mock(AcpClientSideConnection.class);
        var second = Mockito.mock(AcpClientSideConnection.class);
        var run = RunEntity.builder().id(UUID.randomUUID()).build();
        var prompt = Files.writeString(tempDir.resolve("prompt.md"), "do work");
        var servers = List.<AcpMcpServer>of(new AcpMcpServer.Http("issues", "https://example.test/mcp", List.of()));
        var request = new AcpRuntimePort.NodeTurnRequest(AcpRuntimeSnapshots.run(run), null, null, "claude",
                tempDir, prompt, tempDir.resolve("stdout.log"), null, null, null, AcpSessionOperation.NEW_SESSION,
                null, null, null, servers, List.of(), null);
        Mockito.when(manager.ensureRunProcess(request.run(), "claude", null))
                .thenReturn(runProcess(run, first), runProcess(run, second));
        var session = new AcpClientSideConnection.SessionResult("s1", null);
        Mockito.when(first.newSession(tempDir, servers, Duration.ofSeconds(30))).thenReturn(session);
        Mockito.when(first.prompt(Mockito.eq("s1"), Mockito.eq("do work"), Mockito.eq(AcpTurnPolicy.AI_NODE),
                Mockito.any(AcpTurnListener.class), Mockito.any(Duration.class)))
                .thenThrow(new AcpRuntimeException("ACP_REQUEST_FAILED", "interrupted"));
        Mockito.when(second.loadSession(tempDir, "s1", servers, Duration.ofSeconds(30))).thenReturn(session);
        Mockito.when(second.prompt(Mockito.eq("s1"), Mockito.eq("do work"), Mockito.eq(AcpTurnPolicy.AI_NODE),
                Mockito.any(AcpTurnListener.class), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.PromptTurnResult("end_turn", "ok"));

        Assertions.assertEquals("ok", adapter.executeNodeTurn(request).text());
        Mockito.verify(first).newSession(tempDir, servers, Duration.ofSeconds(30));
        Mockito.verify(second).loadSession(tempDir, "s1", servers, Duration.ofSeconds(30));
    }

    @Test
    void preparedTurnExposesSessionAndModelBeforeSendingThePrompt() throws Exception {
        AcpProcessManager manager = Mockito.mock(AcpProcessManager.class);
        var adapter = new AcpRuntimeAdapter(manager, settingsService(), new ObjectMapper());
        var connection = Mockito.mock(AcpClientSideConnection.class);
        var run = RunEntity.builder().id(UUID.randomUUID()).modelResolutionJson("{}").build();
        var process = runProcess(run, connection);
        Path promptPath = Files.writeString(tempDir.resolve("prompt.md"), "do work");
        var request = new AcpRuntimePort.NodeTurnRequest(AcpRuntimeSnapshots.run(run), null, null, "qwen", tempDir, promptPath,
                tempDir.resolve("stdout.log"), null, "model-a", null, null, null, null, null, List.of(), List.of(), null);
        Mockito.when(manager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "qwen", null)).thenReturn(process);
        Mockito.when(connection.newSession(tempDir, List.of(), Duration.ofSeconds(30))).thenReturn(
                new AcpClientSideConnection.SessionResult("session-1",
                        new AcpClientSideConnection.SessionModelState(
                                List.of(new AcpClientSideConnection.ModelInfo("model-a", "Model A", null)), "model-a")));
        Mockito.when(manager.beginPreparedPrompt(process)).thenReturn(true);
        Mockito.when(connection.prompt(Mockito.eq("session-1"), Mockito.eq("do work"),
                Mockito.eq(AcpTurnPolicy.AI_NODE), Mockito.any(AcpTurnListener.class), Mockito.eq(Duration.ofSeconds(30))))
                .thenReturn(new AcpClientSideConnection.PromptTurnResult("end_turn", "ok"));

        try (var prepared = adapter.prepareNodeTurn(request)) {
            Assertions.assertEquals("session-1", prepared.sessionId());
            Assertions.assertEquals("model-a", prepared.modelSelection().effectiveModel());
            Mockito.verify(connection).newSession(tempDir, List.of(), Duration.ofSeconds(30));
            Mockito.verifyNoMoreInteractions(connection);
            Mockito.verify(manager, Mockito.never()).beginPreparedPrompt(process);

            Assertions.assertEquals("ok", adapter.prompt(prepared).text());
            Assertions.assertThrows(AcpRuntimeException.class, () -> adapter.prompt(prepared));
        }
        Mockito.verify(connection, Mockito.times(1)).prompt(Mockito.eq("session-1"), Mockito.eq("do work"),
                Mockito.eq(AcpTurnPolicy.AI_NODE), Mockito.any(AcpTurnListener.class), Mockito.eq(Duration.ofSeconds(30)));
    }

    @Test
    void preparedFollowupSendsOnlyTheCorrectionOnTheSameProcessAndSession() throws Exception {
        var manager = Mockito.mock(AcpProcessManager.class);
        var adapter = new AcpRuntimeAdapter(manager, settingsService(), new ObjectMapper());
        var connection = Mockito.mock(AcpClientSideConnection.class);
        var run = RunEntity.builder().id(UUID.randomUUID()).build();
        var process = runProcess(run, connection);
        Path promptPath = Files.writeString(tempDir.resolve("prompt.md"), "make a change");
        var request = new AcpRuntimePort.NodeTurnRequest(AcpRuntimeSnapshots.run(run), null, null, "qwen", tempDir, promptPath,
                tempDir.resolve("stdout.log"), null, null, null, null, null, null, null, List.of(), List.of(), null);
        Mockito.when(manager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "qwen", null)).thenReturn(process);
        Mockito.when(connection.newSession(tempDir, List.of(), Duration.ofSeconds(30)))
                .thenReturn(new AcpClientSideConnection.SessionResult("session-1", null));
        Mockito.when(manager.beginPreparedPrompt(process)).thenReturn(true);
        Mockito.when(connection.prompt(Mockito.eq("session-1"), Mockito.anyString(), Mockito.eq(AcpTurnPolicy.AI_NODE),
                Mockito.any(AcpTurnListener.class), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.PromptTurnResult("end_turn", "ok"));

        var prepared = adapter.prepareNodeTurn(request);
        try (prepared) {
            Assertions.assertEquals("ok", adapter.prompt(prepared).text());
        }
        try (var followup = prepared.followup(2, System.nanoTime() + Duration.ofSeconds(20).toNanos(),
                "fix the output schema").orElseThrow()) {
            Assertions.assertEquals("session-1", followup.sessionId());
            Assertions.assertEquals("ok", adapter.prompt(followup).text());
        }

        Mockito.verify(manager).ensureRunProcess(AcpRuntimeSnapshots.run(run), "qwen", null);
        Mockito.verify(connection).newSession(tempDir, List.of(), Duration.ofSeconds(30));
        Mockito.verify(connection, Mockito.never()).loadSession(Mockito.any(), Mockito.anyString(), Mockito.anyList(), Mockito.any());
        var prompts = org.mockito.ArgumentCaptor.forClass(String.class);
        Mockito.verify(connection, Mockito.times(2)).prompt(Mockito.eq("session-1"), prompts.capture(),
                Mockito.eq(AcpTurnPolicy.AI_NODE), Mockito.any(AcpTurnListener.class), Mockito.any(Duration.class));
        Assertions.assertEquals(List.of("make a change", "fix the output schema"), prompts.getAllValues());
    }

    @Test
    void ownedPreparationStopsTheProcessIfTheResolvedModelIsGone() throws Exception {
        var manager = Mockito.mock(AcpProcessManager.class);
        var adapter = new AcpRuntimeAdapter(manager, settingsService(), new ObjectMapper());
        var connection = Mockito.mock(AcpClientSideConnection.class);
        var run = RunEntity.builder().id(UUID.randomUUID()).modelResolutionJson("{}").build();
        var process = runProcess(run, connection);
        Path promptPath = Files.writeString(tempDir.resolve("prompt.md"), "do work");
        var request = new AcpRuntimePort.NodeTurnRequest(AcpRuntimeSnapshots.run(run), null, null, "qwen", tempDir, promptPath,
                tempDir.resolve("stdout.log"), null, "removed-model", null, null, null, null, null, List.of(), List.of(), null);
        Mockito.when(manager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "qwen", null)).thenReturn(process);
        Mockito.when(connection.newSession(tempDir, List.of(), Duration.ofSeconds(30))).thenReturn(
                new AcpClientSideConnection.SessionResult("session-1",
                        new AcpClientSideConnection.SessionModelState(
                                List.of(new AcpClientSideConnection.ModelInfo("model-a", "Model A", null)), "model-a")));

        var failure = Assertions.assertThrows(AcpRuntimeException.class, () -> adapter.prepareNodeTurn(request));
        Assertions.assertEquals("RUN_MODEL_UNAVAILABLE", failure.getErrorCode());
        Mockito.verify(manager).stop(run.getId(), "ACP attempt preparation failed");
        Mockito.verify(manager, Mockito.never()).beginPreparedPrompt(process);
    }

    @Test
    void preparedTurnDoesNotPromptAfterTheProcessWasRevoked() throws Exception {
        AcpProcessManager manager = Mockito.mock(AcpProcessManager.class);
        var adapter = new AcpRuntimeAdapter(manager, settingsService(), new ObjectMapper());
        var connection = Mockito.mock(AcpClientSideConnection.class);
        var run = RunEntity.builder().id(UUID.randomUUID()).build();
        var process = runProcess(run, connection);
        Path promptPath = Files.writeString(tempDir.resolve("prompt.md"), "do work");
        var request = new AcpRuntimePort.NodeTurnRequest(AcpRuntimeSnapshots.run(run), null, null, "claude", tempDir, promptPath,
                tempDir.resolve("stdout.log"), null, null, null, null, null, null, null, List.of(), List.of(), null);
        Mockito.when(manager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "claude", null)).thenReturn(process);
        Mockito.when(connection.newSession(tempDir, List.of(), Duration.ofSeconds(30)))
                .thenReturn(new AcpClientSideConnection.SessionResult("session-1", null));

        try (var prepared = adapter.prepareNodeTurn(request)) {
            Mockito.verify(connection).newSession(tempDir, List.of(), Duration.ofSeconds(30));
            Assertions.assertThrows(AcpRuntimeException.class, () -> adapter.prompt(prepared));
            Mockito.verifyNoMoreInteractions(connection);
        }
    }

    @Test
    void judgeTurnPassesReadOnlyRootsToConnection() throws Exception {
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        var task = Mockito.mock(WorkerRunProcesses.Task.class);
        Mockito.when(processManager.beginTask()).thenReturn(task);
        AcpRuntimeAdapter adapter = new AcpRuntimeAdapter(processManager, settingsService(), new ObjectMapper());
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).build();
        Path promptPath = Files.writeString(tempDir.resolve("judge.prompt.md"), "compare");
        List<Path> inputs = List.of(tempDir.resolve("reference"), tempDir.resolve("candidate"));
        Mockito.when(processManager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "claude", null, inputs))
                .thenReturn(runProcess(run, connection));
        Mockito.when(connection.newSession(Mockito.eq(tempDir), Mockito.eq(List.of()), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult("judge-session", null));
        Mockito.when(connection.prompt(Mockito.eq("judge-session"), Mockito.eq("compare"),
                Mockito.eq(AcpTurnPolicy.AI_NODE), Mockito.any(AcpTurnListener.class),
                Mockito.any(Duration.class), Mockito.eq(inputs)))
                .thenReturn(new AcpClientSideConnection.PromptTurnResult("end_turn", "compared"));

        var result = adapter.executeNodeTurn(new AcpRuntimePort.NodeTurnRequest(
                AcpRuntimeSnapshots.run(run), null, null, "claude", tempDir, promptPath, tempDir.resolve("judge.stdout.log"), null,
                null, null, null, null, null, null, List.of(), inputs, null));

        Assertions.assertEquals("compared", result.text());
        var ordered = Mockito.inOrder(processManager, connection, task);
        ordered.verify(processManager).beginTask();
        ordered.verify(connection).prompt(Mockito.eq("judge-session"), Mockito.eq("compare"),
                Mockito.eq(AcpTurnPolicy.AI_NODE), Mockito.any(AcpTurnListener.class),
                Mockito.any(Duration.class), Mockito.eq(inputs));
        ordered.verify(task).close();
        Mockito.verify(processManager, Mockito.times(1)).beginTask();
        Mockito.verify(task, Mockito.times(1)).close();
    }

    @Test
    void judgePromptAndImmediateStopFailuresArePreservedWhenTaskCleanupFails() throws Exception {
        var manager = Mockito.mock(AcpProcessManager.class);
        var task = Mockito.mock(WorkerRunProcesses.Task.class);
        var adapter = new AcpRuntimeAdapter(manager, settingsService(), new ObjectMapper());
        var connection = Mockito.mock(AcpClientSideConnection.class);
        var run = RunEntity.builder().id(UUID.randomUUID()).build();
        Path promptPath = Files.writeString(tempDir.resolve("judge.prompt.md"), "compare");
        var promptFailure = new AcpRuntimeException("ACP_TIMEOUT", "Prompt timed out");
        var stopFailure = new AcpRuntimeException("ACP_TIMEOUT", "Immediate stop was not confirmed");
        var cleanupFailure = new WorkerRunProcesses.TaskCleanupException(new IllegalStateException("Exit not confirmed"));
        Mockito.when(manager.beginTask()).thenReturn(task);
        Mockito.when(manager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "claude", null))
                .thenReturn(runProcess(run, connection));
        Mockito.when(connection.newSession(Mockito.eq(tempDir), Mockito.eq(List.of()), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult("judge-session", null));
        Mockito.when(connection.prompt(Mockito.eq("judge-session"), Mockito.eq("compare"),
                Mockito.eq(AcpTurnPolicy.AI_NODE), Mockito.any(AcpTurnListener.class), Mockito.any(Duration.class)))
                .thenThrow(promptFailure);
        Mockito.doThrow(stopFailure).when(manager).stop(run.getId(), "ACP attempt completion failed");
        Mockito.when(manager.hasUnconfirmedProcesses(run.getId())).thenReturn(true);
        Mockito.doThrow(cleanupFailure).when(task).close();

        var failure = Assertions.assertThrows(RunWorkerUnavailableException.class,
                () -> adapter.executeNodeTurn(new AcpRuntimePort.NodeTurnRequest(
                        AcpRuntimeSnapshots.run(run), null, null, "claude", tempDir, promptPath,
                        tempDir.resolve("judge.stdout.log"), null,
                        null, null, null, null, null, null, List.of(), List.of(), null)));

        Assertions.assertSame(stopFailure, failure.getCause());
        Assertions.assertArrayEquals(new Throwable[]{promptFailure, cleanupFailure}, stopFailure.getSuppressed());
        Mockito.verify(connection).prompt(Mockito.eq("judge-session"), Mockito.eq("compare"),
                Mockito.eq(AcpTurnPolicy.AI_NODE), Mockito.any(AcpTurnListener.class), Mockito.any(Duration.class));
        Mockito.verify(manager).stop(run.getId(), "ACP attempt completion failed");
        Mockito.verify(task).close();
    }

    @Test
    void nodeTurnKeepsAlreadySelectedModelWithoutSwitching() throws Exception {
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        AcpRuntimeAdapter adapter = new AcpRuntimeAdapter(processManager, settingsService(), new ObjectMapper());
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).modelResolutionJson("{}").build();
        Path promptPath = Files.writeString(tempDir.resolve("qwen.prompt.md"), "do work");
        Mockito.when(processManager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "qwen", null))
                .thenReturn(runProcess(run, connection));
        Mockito.when(connection.newSession(tempDir, List.of(), Duration.ofSeconds(30)))
                .thenReturn(new AcpClientSideConnection.SessionResult(
                        "session-1",
                        new AcpClientSideConnection.SessionModelState(
                                List.of(new AcpClientSideConnection.ModelInfo("model-a", "Model A", null)),
                                "model-a")));
        Mockito.when(connection.prompt(Mockito.eq("session-1"), Mockito.eq("do work"),
                Mockito.eq(AcpTurnPolicy.AI_NODE), Mockito.any(AcpTurnListener.class),
                Mockito.eq(Duration.ofSeconds(30))))
                .thenReturn(new AcpClientSideConnection.PromptTurnResult("end_turn", "ok"));

        var result = adapter.executeNodeTurn(new AcpRuntimePort.NodeTurnRequest(
                AcpRuntimeSnapshots.run(run), null, null, "qwen", tempDir, promptPath, tempDir.resolve("qwen.stdout.log"), null,
                "model-a", null, null, null, null, null, List.of(), List.of(), null));

        Assertions.assertEquals("model-a", result.modelSelection().effectiveModel());
        Assertions.assertEquals("ok", result.text());
        Mockito.verify(connection, Mockito.never())
                .setModel(Mockito.anyString(), Mockito.anyString(), Mockito.any(Duration.class));
    }

    @Test
    void nodeTurnWithoutStderrLeavesNoStderrFile() throws Exception {
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        AcpRuntimeAdapter adapter = new AcpRuntimeAdapter(processManager, settingsService(), new ObjectMapper());
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).build();
        AcpRunProcess runProcess = runProcess(run, connection);
        Path stderrLog = tempDir.resolve("agent.stderr.log");
        Path promptPath = tempDir.resolve("agent.prompt.md");
        Files.writeString(promptPath, "do work");
        Mockito.when(processManager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "claude", stderrLog)).thenReturn(runProcess);
        Mockito.when(connection.newSession(Mockito.eq(tempDir), Mockito.eq(List.of()), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult("s1", null));
        Mockito.when(connection.prompt(
                        Mockito.eq("s1"),
                        Mockito.eq("do work"),
                        Mockito.eq(AcpTurnPolicy.AI_NODE),
                        Mockito.any(AcpTurnListener.class),
                        Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.PromptTurnResult("end_turn", "ok"));
        Mockito.when(connection.takeStderrTail()).thenReturn("");

        adapter.executeNodeTurn(new AcpRuntimePort.NodeTurnRequest(
                AcpRuntimeSnapshots.run(run), null, null, "claude", tempDir, promptPath, tempDir.resolve("agent.stdout.log"), stderrLog,
                null, null, null, null, null, null, List.of(), List.of(), null));

        Assertions.assertFalse(Files.exists(stderrLog));
    }

    @Test
    void executeAskTurnUsesEnsureRunProcessForSuspendedRun() {
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        AcpProcessSettings settingsService = Mockito.mock(AcpProcessSettings.class);
        AcpRuntimeAdapter adapter = new AcpRuntimeAdapter(processManager, settingsService, new ObjectMapper());
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        Process process = Mockito.mock(Process.class);
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .acpProcessStatus(AcpProcessStatus.SUSPENDED)
                .build();
        AcpRunProcess runProcess = new AcpRunProcess(
                runId,
                "codex",
                "codex --acp",
                process,
                connection,
                tempDir,
                Instant.parse("2026-07-16T00:00:00Z"),
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.parse("2026-07-16T00:00:01Z"))
        );
        Mockito.when(processManager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "codex", null)).thenReturn(runProcess);
        Mockito.when(connection.loadSession(Mockito.eq(tempDir), Mockito.eq("session-1"), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult("session-1", null));
        Mockito.when(settingsService.getAiTimeoutSeconds()).thenReturn(30);
        Mockito.when(connection.prompt(
                        Mockito.eq("session-1"),
                        Mockito.eq("question"),
                        Mockito.eq(AcpTurnPolicy.ASK_AGENT),
                        Mockito.any(AcpTurnListener.class),
                        Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.PromptTurnResult("end_turn", "answer"));

        AcpTurnResult result = adapter.executeAskTurn(new AcpRuntimePort.AskTurnRequest(
                AcpRuntimeSnapshots.run(run),
                UUID.randomUUID(),
                "codex",
                tempDir,
                "question",
                tempDir.resolve("stdout.log"),
                null,
                null,
                "session-1"
        ), Mockito.mock(AcpTurnListener.class));

        Assertions.assertEquals("answer", result.text());
        Mockito.verify(processManager).ensureRunProcess(AcpRuntimeSnapshots.run(run), "codex", null);
        Mockito.verify(connection).loadSession(tempDir, "session-1", Duration.ofSeconds(30));
    }

    @Test
    void askTurnDumpsCapturedStderrToAskStderrLog() throws Exception {
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        AcpRuntimeAdapter adapter = new AcpRuntimeAdapter(processManager, settingsService(), new ObjectMapper());
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).build();
        AcpRunProcess runProcess = runProcess(run, connection);
        Path stderrLog = tempDir.resolve("ask.stderr.log");
        Mockito.when(processManager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "codex", stderrLog)).thenReturn(runProcess);
        Mockito.when(connection.loadSession(Mockito.eq(tempDir), Mockito.eq("session-1"), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult("session-1", null));
        Mockito.when(connection.prompt(
                        Mockito.eq("session-1"),
                        Mockito.eq("question"),
                        Mockito.eq(AcpTurnPolicy.ASK_AGENT),
                        Mockito.any(AcpTurnListener.class),
                        Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.PromptTurnResult("end_turn", "answer"));
        Mockito.when(connection.takeStderrTail()).thenReturn("warn: token refresh failed");

        AcpTurnResult result = adapter.executeAskTurn(new AcpRuntimePort.AskTurnRequest(
                AcpRuntimeSnapshots.run(run),
                UUID.randomUUID(),
                "codex",
                tempDir,
                "question",
                tempDir.resolve("ask.stdout.log"),
                stderrLog,
                null,
                "session-1"
        ), Mockito.mock(AcpTurnListener.class));

        Assertions.assertEquals("answer", result.text());
        Assertions.assertEquals("warn: token refresh failed\n", Files.readString(stderrLog));
    }

    @Test
    void executeAskTurnRejectsUnavailableRequestedModelForResolvedRun() {
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        AcpProcessSettings settingsService = Mockito.mock(AcpProcessSettings.class);
        AcpRuntimeAdapter adapter = new AcpRuntimeAdapter(processManager, settingsService, new ObjectMapper());
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .modelResolutionJson("{\"version\":1,\"selected_model\":\"model-a\"}")
                .build();
        AcpRunProcess runProcess = new AcpRunProcess(
                runId,
                "codex",
                "codex --acp",
                Mockito.mock(Process.class),
                connection,
                tempDir,
                Instant.parse("2026-07-16T00:00:00Z"),
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.parse("2026-07-16T00:00:01Z"))
        );
        Mockito.when(processManager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "codex", null)).thenReturn(runProcess);
        Mockito.when(connection.loadSession(Mockito.eq(tempDir), Mockito.eq("session-1"), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult(
                        "session-1",
                        new AcpClientSideConnection.SessionModelState(
                                List.of(new AcpClientSideConnection.ModelInfo("model-b", "Model B", null)),
                                "model-b"
                        )
                ));
        Mockito.when(settingsService.getAiTimeoutSeconds()).thenReturn(30);

        AcpRuntimeException exception = Assertions.assertThrows(
                AcpRuntimeException.class,
                () -> adapter.executeAskTurn(new AcpRuntimePort.AskTurnRequest(
                        AcpRuntimeSnapshots.run(run),
                        UUID.randomUUID(),
                        "codex",
                        tempDir,
                        "question",
                        tempDir.resolve("strict-model-stdout.log"),
                        null,
                        "model-a",
                        "session-1"
                ), Mockito.mock(AcpTurnListener.class))
        );

        Assertions.assertEquals("RUN_MODEL_UNAVAILABLE", exception.getErrorCode());
        Mockito.verify(connection, Mockito.never()).prompt(
                Mockito.anyString(),
                Mockito.anyString(),
                Mockito.any(),
                Mockito.any(),
                Mockito.any()
        );
    }

    @Test
    void executeAskTurnKeepsCurrentModelFallbackForLegacyRun() {
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        AcpProcessSettings settingsService = Mockito.mock(AcpProcessSettings.class);
        AcpRuntimeAdapter adapter = new AcpRuntimeAdapter(processManager, settingsService, new ObjectMapper());
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).build();
        AcpRunProcess runProcess = new AcpRunProcess(
                runId,
                "codex",
                "codex --acp",
                Mockito.mock(Process.class),
                connection,
                tempDir,
                Instant.parse("2026-07-16T00:00:00Z"),
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.parse("2026-07-16T00:00:01Z"))
        );
        Mockito.when(processManager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "codex", null)).thenReturn(runProcess);
        Mockito.when(connection.loadSession(Mockito.eq(tempDir), Mockito.eq("session-1"), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult(
                        "session-1",
                        new AcpClientSideConnection.SessionModelState(
                                List.of(new AcpClientSideConnection.ModelInfo("model-b", "Model B", null)),
                                "model-b"
                        )
                ));
        Mockito.when(settingsService.getAiTimeoutSeconds()).thenReturn(30);
        Mockito.when(connection.prompt(
                        Mockito.eq("session-1"),
                        Mockito.eq("question"),
                        Mockito.eq(AcpTurnPolicy.ASK_AGENT),
                        Mockito.any(AcpTurnListener.class),
                        Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.PromptTurnResult("end_turn", "answer"));

        AcpTurnResult result = adapter.executeAskTurn(new AcpRuntimePort.AskTurnRequest(
                AcpRuntimeSnapshots.run(run),
                UUID.randomUUID(),
                "codex",
                tempDir,
                "question",
                tempDir.resolve("legacy-model-stdout.log"),
                null,
                "model-a",
                "session-1"
        ), Mockito.mock(AcpTurnListener.class));

        Assertions.assertEquals("model-b", result.modelSelection().effectiveModel());
        Assertions.assertEquals("fallback_current_model", result.modelSelection().selectionReason());
        Mockito.verify(connection, Mockito.never())
                .setModel(Mockito.anyString(), Mockito.anyString(), Mockito.any(Duration.class));
    }

    private AcpProcessSettings settingsService() {
        AcpProcessSettings settingsService = Mockito.mock(AcpProcessSettings.class);
        Mockito.when(settingsService.getAiTimeoutSeconds()).thenReturn(30);
        return settingsService;
    }

    private AcpRunProcess runProcess(RunEntity run, AcpClientSideConnection connection) {
        return new AcpRunProcess(
                run.getId(),
                "claude",
                "claude --acp",
                Mockito.mock(Process.class),
                connection,
                tempDir,
                Instant.parse("2026-07-16T00:00:00Z"),
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.parse("2026-07-16T00:00:01Z"))
        );
    }

    @Test
    void strictSelectionNormalizesAdvertisedModelIdsLikeRunCreation() {
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        AcpRuntimeAdapter adapter = new AcpRuntimeAdapter(
                Mockito.mock(AcpProcessManager.class),
                Mockito.mock(AcpProcessSettings.class),
                new ObjectMapper()
        );
        AcpClientSideConnection.SessionResult session = new AcpClientSideConnection.SessionResult(
                "session-1",
                new AcpClientSideConnection.SessionModelState(
                        List.of(new AcpClientSideConnection.ModelInfo(" model-a ", "Model A", null)),
                        "previous-model"
                )
        );

        AcpModelSelection selection = ReflectionTestUtils.invokeMethod(
                adapter,
                "selectModel",
                connection,
                session,
                "model-a",
                true,
                Duration.ofSeconds(30)
        );

        Assertions.assertNotNull(selection);
        Assertions.assertEquals("model-a", selection.effectiveModel());
        Mockito.verify(connection).setModel("session-1", "model-a", Duration.ofSeconds(30));
    }

    @Test
    void loadSessionModelsIgnoresNullCatalogEntries() {
        AcpProcessManager processManager = Mockito.mock(AcpProcessManager.class);
        AcpClientSideConnection connection = Mockito.mock(AcpClientSideConnection.class);
        AcpRuntimeAdapter adapter = new AcpRuntimeAdapter(
                processManager,
                Mockito.mock(AcpProcessSettings.class),
                new ObjectMapper()
        );
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).build();
        AcpRunProcess runProcess = new AcpRunProcess(
                runId,
                "codex",
                "codex --acp",
                Mockito.mock(Process.class),
                connection,
                tempDir,
                Instant.parse("2026-07-16T00:00:00Z"),
                new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.parse("2026-07-16T00:00:01Z"))
        );
        Mockito.when(processManager.ensureRunProcess(AcpRuntimeSnapshots.run(run), "codex")).thenReturn(runProcess);
        Mockito.when(connection.loadSession(Mockito.eq(tempDir), Mockito.eq("session-1"), Mockito.any(Duration.class)))
                .thenReturn(new AcpClientSideConnection.SessionResult(
                        "session-1",
                        new AcpClientSideConnection.SessionModelState(
                                java.util.Arrays.asList(
                                        null,
                                        new AcpClientSideConnection.ModelInfo("model-a", "Model A", null)
                                ),
                                "model-a"
                        )
                ));

        AcpSessionModels models = adapter.loadSessionModels(new AcpRuntimePort.SessionModelsRequest(
                AcpRuntimeSnapshots.run(run),
                UUID.randomUUID(),
                "codex",
                tempDir,
                "session-1"
        ));

        Assertions.assertEquals(List.of("model-a"), models.availableModels().stream()
                .map(model -> model.modelId())
                .toList());
    }
}
