package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class AcpCompletionProtocolTest {
    @TempDir Path workspace;

    private AcpClientSideConnection connect(String provider, String mode) throws Exception {
        Process process = new CompletionTestProcess(mode, workspace);
        var connection = new AcpClientSideConnection(process, workspace, new ObjectMapper(), provider);
        connection.initialize(Duration.ofSeconds(3));
        return connection;
    }

    @ParameterizedTest
    @ValueSource(strings = {"qwen", "gigacode"})
    void waitsForBothWorkersAndParentCallbacksAfterPromptResponse(String provider) throws Exception {
        try (var connection = connect(provider, "qwen")) {
            var result = connection.prompt("root", "start", AcpTurnPolicy.AI_NODE, null, Duration.ofSeconds(4));
            assertEquals("end_turn", result.stopReason());
            assertEquals("initialab", result.text());
            assertEquals("a", Files.readString(workspace.resolve("a.txt")));
            assertEquals("b", Files.readString(workspace.resolve("b.txt")));
            assertFalse(connection.hasActiveTurn());
        }
    }

    @Test
    void codexWaitsForNestedChildrenThenFinalizesParent() throws Exception {
        try (var connection = connect("codex", "codex")) {
            var result = connection.prompt("root", "start", AcpTurnPolicy.AI_NODE, null, Duration.ofSeconds(4));
            assertEquals("initialfinalized", result.text());
        }
    }

    @Test
    void openCodeNegotiatesChildUpdatesAndWaitsForNestedChildCallbacks() throws Exception {
        try (var connection = connect("opencode", "opencode")) {
            var result = connection.prompt("root", "start", AcpTurnPolicy.AI_NODE, null, Duration.ofSeconds(4));
            assertEquals("initialfinalized", result.text());
            assertEquals("child result", Files.readString(workspace.resolve("b.txt")));
        }
    }

    @Test
    void historicalIdleOnLoadDoesNotProveThatRestoredChildrenStopped() throws Exception {
        try (var connection = connect("codex", "codex-replay")) {
            connection.loadSession(workspace, "root", Duration.ofSeconds(3));
            var error = assertThrows(AcpRuntimeException.class,
                    () -> connection.prompt("root", "start", AcpTurnPolicy.AI_NODE, null, Duration.ofSeconds(3)));
            assertEquals("ACP_COMPLETION_RESIDUAL_WORK", error.getErrorCode());
            assertEquals(0, ((CompletionTestProcess) connection.process()).promptCount);
        }
    }

    @Test
    void abortAfterPromptResponseWakesTheCompletionWait() throws Exception {
        try (var connection = connect("qwen", "timeout")) {
            var turn = CompletableFuture.supplyAsync(() -> connection.prompt("root", "start",
                    AcpTurnPolicy.AI_NODE, null, Duration.ofSeconds(30)));
            assertTrue(((CompletionTestProcess) connection.process()).parentResponded.await(2, TimeUnit.SECONDS));
            assertTrue(connection.hasActiveTurn());
            connection.abortActiveTurn("disconnected");
            var error = assertThrows(ExecutionException.class, () -> turn.get(2, TimeUnit.SECONDS));
            assertEquals("ACP_COMPLETION_OBSERVATION_LOST", ((AcpRuntimeException) error.getCause()).getErrorCode());
            assertFalse(connection.hasActiveTurn());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"eof", "timeout"})
    void lossAndTimeoutNeverReturnSuccessfulTurn(String mode) throws Exception {
        try (var connection = connect("qwen", mode)) {
            var error = assertThrows(AcpRuntimeException.class,
                    () -> connection.prompt("root", "start", AcpTurnPolicy.AI_NODE, null, Duration.ofMillis(400)));
            assertTrue(error.getErrorCode().startsWith("ACP_COMPLETION_"));
            assertFalse(connection.hasActiveTurn());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"qwen", "gigacode"})
    void qwenForegroundUnregisterAndChildOwnedMonitorCompleteWithoutRootNotifications(String provider) throws Exception {
        try (var connection = connect(provider, "qwen-foreground")) {
            var result = connection.prompt("root", "start", AcpTurnPolicy.AI_NODE, null, Duration.ofSeconds(4));
            assertEquals("end_turn", result.stopReason());
        }
    }

    @Test
    void clientInitiatedCancelReturnsCancelledResultWithoutCompletionFailure() throws Exception {
        try (var connection = connect("qwen", "client-cancel")) {
            var turn = CompletableFuture.supplyAsync(() ->
                    connection.prompt("root", "start", AcpTurnPolicy.AI_NODE, null, Duration.ofSeconds(10)));
            assertTrue(((CompletionTestProcess) connection.process()).promptReceived.await(3, TimeUnit.SECONDS));
            connection.cancel("root");
            var result = turn.get(3, TimeUnit.SECONDS);
            assertEquals("cancelled", result.stopReason());
            assertEquals("initial", result.text());
            assertFalse(connection.hasActiveTurn());
        }
    }

    @Test
    void compactionWatchCancelsRealTurnAndReceivesCancelledResult() throws Exception {
        try (var connection = connect("qwen", "client-cancel")) {
            var watch = new AcpContextCompactionWatch(connection, "root", 1_000, 80);
            var listener = watch.wrap(() -> AcpTurnPolicy.AI_NODE);
            var turn = CompletableFuture.supplyAsync(() ->
                    connection.prompt("root", "start", AcpTurnPolicy.AI_NODE, listener, Duration.ofSeconds(10)));
            assertTrue(((CompletionTestProcess) connection.process()).promptReceived.await(3, TimeUnit.SECONDS));
            listener.onUsage(new ru.hgd.sdlc.domain.execution.TokenUsage(
                    900, 0, 0, 0, 0, 0, 900, true, 1, 0, java.util.Map.of()), "test");
            var result = turn.get(5, TimeUnit.SECONDS);
            assertEquals("cancelled", result.stopReason());
            assertEquals("initial", result.text());
            assertFalse(connection.hasActiveTurn());
        }
    }

    @Test
    void claudeUsesSynchronousBridgeWithoutSendingAnExtraPrompt() throws Exception {
        try (var connection = connect("claude", "claude")) {
            var result = connection.prompt("root", "start", AcpTurnPolicy.AI_NODE, null, Duration.ofSeconds(3));
            assertEquals("initial", result.text());
        }
    }

    @Test
    void unsupportedOpenCodeFailsBeforeModelWorkButAskKeepsItsPolicy() throws Exception {
        try (var connection = connect("opencode", "qwen")) {
            var error = assertThrows(AcpRuntimeException.class,
                    () -> connection.prompt("root", "start", AcpTurnPolicy.AI_NODE, null, Duration.ofSeconds(3)));
            assertEquals("ACP_COMPLETION_UNSUPPORTED", error.getErrorCode());
            var result = connection.prompt("root", "ask", AcpTurnPolicy.ASK_AGENT, null, Duration.ofSeconds(3));
            assertEquals("initial", result.text());
        }
    }
}
