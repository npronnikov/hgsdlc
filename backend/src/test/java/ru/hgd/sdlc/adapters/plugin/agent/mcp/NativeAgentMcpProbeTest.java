package ru.hgd.sdlc.adapters.plugin.agent.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class NativeAgentMcpProbeTest {
    private final ObjectMapper json = new ObjectMapper();
    private final AgentMcpProbe.Request request = mock(AgentMcpProbe.Request.class);
    private final Process process = mock(Process.class);
    private final ByteArrayOutputStream requests = new ByteArrayOutputStream();
    @TempDir Path temp;

    @BeforeEach
    void prepare() throws Exception {
        when(request.workspace()).thenReturn(temp);
        when(request.serverName()).thenReturn("target");
        when(request.remaining()).thenReturn(Duration.ofSeconds(2));
        when(request.start(anyList(), anyMap())).thenReturn(process);
        when(request.launchCommand()).thenReturn("npx -y @agentclientprotocol/codex-acp");
        when(process.getOutputStream()).thenReturn(requests);
        when(process.getErrorStream()).thenReturn(InputStream.nullInputStream());
        when(process.isAlive()).thenReturn(true);
    }

    private void stdout(String text) {
        when(process.getInputStream()).thenReturn(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void codexFollowsCursorAndAcceptsConfirmedZeroTools() throws Exception {
        stdout("""
                {"id":1,"result":{}}
                {"method":"ignored","params":{}}
                {"id":2,"result":{"data":[{"name":"other","tools":{}}],"nextCursor":"page2"}}
                {"id":3,"result":{"data":[{"name":"target","toolsError":null,"tools":{}}],"nextCursor":null}}
                """);
        var result = new CodexMcpDiagnostics(json).diagnose(request);
        assertTrue(result.success());
        assertEquals(0, result.toolCount());
        assertTrue(requests.toString(StandardCharsets.UTF_8).contains("\"cursor\":\"page2\""));
        verify(request).recordOutput(argThat(row -> "target".equals(row.path("name").asText())));
    }

    @Test
    void codexToolsErrorTakesPrecedenceOverEmptyMap() throws Exception {
        stdout("""
                {"id":1,"result":{}}
                {"id":2,"result":{"data":[{"name":"target","tools":{},"toolsError":"handshake failed"}]}}
                """);
        var result = new CodexMcpDiagnostics(json).diagnose(request);
        assertFalse(result.success());
        assertEquals("handshake failed", result.error());
    }

    @Test
    void codexOlderProtocolWithoutToolsErrorCannotConfirmEmptyInventory() throws Exception {
        stdout("""
                {"id":1,"result":{}}
                {"id":2,"result":{"data":[{"name":"target","tools":{}}]}}
                """);
        var result = new CodexMcpDiagnostics(json).diagnose(request);
        assertFalse(result.success());
        assertEquals("UNSUPPORTED", result.stage());
    }

    @ParameterizedTest
    @CsvSource({"failed,false", "needs_auth,false", "needs_auth,true"})
    void openCodePollsSamePrivateServerUntilItReportsNamedFailure(String status, boolean administrator) throws Exception {
        when(request.administrator()).thenReturn(administrator);
        when(request.launchCommand()).thenReturn("\"/opt/operator tools/opencode\" acp --log-level 'debug'");
        AtomicInteger polls = new AtomicInteger();
        AtomicReference<String> credentials = new AtomicReference<>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/mcp", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (!credentials.get().equals(auth) || !exchange.getRequestURI().getQuery().contains("directory=")) {
                exchange.sendResponseHeaders(401, -1);
            } else {
                String rows = switch (polls.incrementAndGet()) {
                    case 1 -> "[]";
                    case 2 -> "[{\"name\":\"target\",\"status\":{\"status\":\"pending\"}}]";
                    default -> "[{\"name\":\"target\",\"status\":{\"status\":\"" + status + "\",\"error\":\"fixture list failed\"}}]";
                };
                byte[] body = ("{\"data\":" + rows + "}").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        server.start();
        try {
            stdout("{\"url\":\"http://127.0.0.1:" + server.getAddress().getPort() + "\"}\n");
            when(request.start(anyList(), anyMap())).thenAnswer(invocation -> {
                List<String> argv = invocation.getArgument(0);
                assertEquals(List.of("/opt/operator tools/opencode", "serve", "--log-level", "debug"), argv.subList(0, 4));
                assertTrue(argv.contains("--stdio"));
                Map<String, String> env = invocation.getArgument(1);
                assertEquals(!administrator, env.containsKey("XDG_DATA_HOME"));
                String password = env.get("OPENCODE_SERVER_PASSWORD");
                assertNotNull(password);
                credentials.set("Basic " + Base64.getEncoder().encodeToString(
                        ("opencode:" + password).getBytes(StandardCharsets.UTF_8)));
                return process;
            });
            var result = new OpenCodeMcpDiagnostics(json).diagnose(request);
            assertFalse(result.success());
            if ("needs_auth".equals(status) && !administrator) {
                assertEquals("UNSUPPORTED", result.stage());
                assertTrue(result.error().contains("OAuth"));
            } else {
                assertEquals("fixture list failed", result.error());
            }
            assertEquals(3, polls.get());
            verify(request, times(1)).start(anyList(), anyMap());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void opaqueWrapperIsReportedAsUnsupportedWithoutLaunchingAnotherAgent() throws Exception {
        when(request.launchCommand()).thenReturn("custom-company-agent");
        assertEquals("UNSUPPORTED", new CodexMcpDiagnostics(json).diagnose(request).stage());
        assertEquals("UNSUPPORTED", new OpenCodeMcpDiagnostics(json).diagnose(request).stage());
        when(request.launchCommand()).thenReturn("opencode acp --login");
        assertEquals("UNSUPPORTED", new OpenCodeMcpDiagnostics(json).diagnose(request).stage());
        when(request.launchCommand()).thenReturn("codex-acp | other");
        assertEquals("UNSUPPORTED", new CodexMcpDiagnostics(json).diagnose(request).stage());
        verify(request, never()).start(anyList(), anyMap());
    }
}
