package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.execution.acp.AcpRunLaunch;
import ru.hgd.sdlc.application.execution.acp.AcpSessionOperation;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.mcp.AcpMcpServer;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessSettings;
import ru.hgd.sdlc.application.execution.port.out.AcpRuntimePort;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real CLI, local model and STDIO servers. No provider credentials or model quota required. */
@Tag("qwen-cli")
@EnabledIfEnvironmentVariable(named = "QWEN_TEST_CLI", matches = ".+")
class AcpQwenMcpStartupTest {
    private static final Path TOOLS = Path.of("../testing/tools").toAbsolutePath().normalize();
    private static final Duration TIMEOUT = Duration.ofSeconds(45);

    private final ObjectMapper mapper = new ObjectMapper();
    private final AcpProcessSettings settings = mock(AcpProcessSettings.class);
    private final UUID id = UUID.randomUUID();

    @TempDir
    Path tempDir;
    private Path root;
    private Process model;
    private AcpProcessLauncher launcher;

    @BeforeEach
    void startLocalModel() throws Exception {
        root = tempDir.resolve("run");
        model = new ProcessBuilder("node", TOOLS.resolve("qwen-env-smoke.mjs").toString(), "--serve")
                .directory(tempDir.toFile()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        var url = model.inputReader().readLine();
        assertNotNull(url);
        when(settings.getRuntimeAgentLaunchCommand("qwen"))
                .thenReturn("exec \"" + System.getenv("QWEN_TEST_CLI") + "\" --acp");
        launcher = new AcpProcessLauncher(settings, mapper, QwenFixture.profile(tempDir, url));
    }

    @AfterEach
    void stopLocalModel() throws Exception {
        if (model != null) model.destroyForcibly().waitFor();
    }

    @Test
    @Timeout(120)
    void firstPromptSeesOnlyCurrentMcpToolsAcrossSessionsAndAfterReload() throws Exception {
        var alpha = slowServer("alpha", "slow_alpha", 1_500);
        var beta = slowServer("beta", "slow_beta", 1_500);
        String saved;
        var started = launcher.startRun("qwen", root, id, null, TIMEOUT);
        try {
            var connection = started.connection();
            checkFirstPrompt(connection, connection.newSession(root, TIMEOUT), List.of());
            var session = connection.newSession(root, List.of(alpha), TIMEOUT);
            saved = session.sessionId();
            checkFirstPrompt(connection, session, List.of("slow_alpha"));
            checkFirstPrompt(connection, connection.newSession(root, List.of(beta), TIMEOUT), List.of("slow_beta"));
            checkFirstPrompt(connection, connection.newSession(root, TIMEOUT), List.of());
        } finally {
            launcher.stop(started);
        }
        // Change the tool on the same server so replaying the old tool list cannot satisfy the check.
        var resumed = launcher.startRun("qwen", root, id, null, TIMEOUT);
        try {
            var connection = resumed.connection();
            var updated = slowServer("alpha", "slow_updated", 1_500);
            var loaded = connection.loadSession(root, saved, List.of(updated), TIMEOUT);
            checkFirstPrompt(connection, loaded, List.of("slow_updated"));
        } finally {
            launcher.stop(resumed);
        }
    }

    @Test
    @Timeout(60)
    void platformTimeoutRetriesNewSessionWhileTheFirstMcpHandshakeIsStillPending() throws Exception {
        when(settings.getAiTimeoutSeconds()).thenReturn(10);
        var resume = spy(new AcpSessionResumeProperties());
        resume.setMaxAttempts(2);
        resume.setInitialBackoff(Duration.ZERO);
        var manager = mock(AcpProcessManager.class);
        var adapter = new AcpRuntimeAdapter(manager, settings, mapper, resume);
        var run = new AcpRunLaunch(id, root.toString(), null, false);
        var servers = List.of(slowServer("alpha", "slow_alpha", 15_000));
        var prompt = Files.writeString(tempDir.resolve("prompt.md"), "MCP startup probe");
        var request = new AcpRuntimePort.NodeTurnRequest(run, null, null, "qwen", root,
                prompt, tempDir.resolve("stdout.log"), null, null, null,
                AcpSessionOperation.NEW_SESSION, null, null, null, servers, List.of(), null);
        var started = launcher.startRun("qwen", root, id, null, TIMEOUT);
        try {
            var connection = spy(started.connection());
            var process = new AcpRunProcess(id, "qwen", started.command(), started.process(), connection, root,
                    started.startedAt(), new AcpRunProcess.State(AcpProcessStatus.IDLE, Instant.now()));
            when(manager.ensureRunProcess(run, "qwen", null)).thenReturn(process);
            when(manager.beginPreparedPrompt(process)).thenReturn(true);
            try (var prepared = adapter.prepareNodeTurn(request)) {
                verify(resume).isRetryable("ACP_TIMEOUT");
                verify(connection, times(2)).newSession(root, servers, Duration.ofSeconds(10));
                assertFalse(Files.exists(tempDir.resolve("observed")));
                assertEquals("OK", adapter.prompt(prepared).text().strip());
                assertEquals("[\"slow_alpha\"]", Files.readAllLines(tempDir.resolve("tools.jsonl")).getFirst());
            }
        } finally {
            launcher.stop(started);
        }
    }

    private AcpMcpServer slowServer(String name, String tool, int delayMs) {
        return new AcpMcpServer.Stdio(name, "node",
                List.of(TOOLS.resolve("mcp-server/slow.fixture.js").toString(), tool, Integer.toString(delayMs)), List.of());
    }

    private void checkFirstPrompt(AcpClientSideConnection connection, AcpClientSideConnection.SessionResult session,
            List<String> expected) throws Exception {
        var calls = tempDir.resolve("tools.jsonl");
        int before = Files.exists(calls) ? Files.readAllLines(calls).size() : 0;
        var policy = AcpTurnPolicy.AI_NODE;
        var result = connection.prompt(session.sessionId(), "MCP startup probe", policy, () -> policy, TIMEOUT);
        assertEquals("OK", result.text().strip());
        var requests = Files.readAllLines(calls);
        assertTrue(requests.size() > before, "Missing model request for the MCP probe");
        assertEquals(mapper.writeValueAsString(expected), requests.get(before));
    }
}
