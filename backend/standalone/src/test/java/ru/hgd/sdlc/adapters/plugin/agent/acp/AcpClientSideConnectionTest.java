package ru.hgd.sdlc.adapters.plugin.agent.acp;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.mcp.AcpMcpServer;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.domain.execution.TokenUsage;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AcpClientSideConnectionTest {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @TempDir
    Path workspaceRoot;

    @Test
    void promptNotifiesListenerForTokenUsageSessionUpdates() throws Exception {
        FakeAcpProcess process = new FakeAcpProcess(objectMapper);
        try (AcpClientSideConnection connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper)) {
            List<TokenUsage> usages = new CopyOnWriteArrayList<>();
            AcpTurnListener listener = new AcpTurnListener() {
                @Override
                public AcpTurnPolicy turnPolicy() {
                    return AcpTurnPolicy.AI_NODE;
                }

                @Override
                public void onUsage(TokenUsage usage, String source) {
                    usages.add(usage);
                    assertEquals("acp:session/update.token_usage", source);
                }
            };

            AcpClientSideConnection.PromptTurnResult result = connection.prompt(
                    "session-1",
                    "hello",
                    AcpTurnPolicy.AI_NODE,
                    listener,
                    Duration.ofSeconds(2)
            );

            assertEquals("end_turn", result.stopReason());
            assertEquals(2, usages.size());
            assertEquals(120, usages.get(0).inputTokens());
            assertEquals(45, usages.get(0).outputTokens());
            assertEquals(165, usages.get(0).totalTokens());
            assertEquals(121, usages.get(1).inputTokens());
            assertEquals(46, usages.get(1).outputTokens());
            assertEquals(167, usages.get(1).totalTokens());
        }
        process.assertNoFailure();
    }

    @Test
    void promptNotifiesListenerForQwenAgentMessageChunkUsageMetadata() throws Exception {
        FakeAcpProcess process = new FakeAcpProcess(objectMapper, List.of("""
                {"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"session-1","update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":""},"_meta":{"usage":{"inputTokens":321,"outputTokens":54,"totalTokens":375,"thoughtTokens":13,"cachedReadTokens":8},"durationMs":1200}}}}
                """));
        try (AcpClientSideConnection connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper)) {
            List<TokenUsage> usages = new CopyOnWriteArrayList<>();
            AcpTurnListener listener = new AcpTurnListener() {
                @Override
                public AcpTurnPolicy turnPolicy() {
                    return AcpTurnPolicy.AI_NODE;
                }

                @Override
                public void onUsage(TokenUsage usage, String source) {
                    usages.add(usage);
                    assertEquals("acp:session/update.agent_message_chunk._meta.usage", source);
                }
            };

            connection.prompt(
                    "session-1",
                    "hello",
                    AcpTurnPolicy.AI_NODE,
                    listener,
                    Duration.ofSeconds(2)
            );

            assertEquals(1, usages.size());
            assertEquals(321, usages.get(0).inputTokens());
            assertEquals(54, usages.get(0).outputTokens());
            assertEquals(375, usages.get(0).totalTokens());
            assertEquals(13, usages.get(0).reasoningOutputTokens());
            assertEquals(8, usages.get(0).cacheReadInputTokens());
        }
        process.assertNoFailure();
    }

    @Test
    void promptNotifiesListenerForPromptResultUsage() throws Exception {
        FakeAcpProcess process = new FakeAcpProcess(
                objectMapper,
                List.of(),
                """
                {"stopReason":"end_turn","usage":{"inputTokens":321,"outputTokens":54,"totalTokens":375,"thoughtTokens":13,"cachedReadTokens":8}}
                """
        );
        try (AcpClientSideConnection connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper)) {
            List<TokenUsage> usages = new CopyOnWriteArrayList<>();
            List<String> sources = new CopyOnWriteArrayList<>();
            AcpTurnListener listener = new AcpTurnListener() {
                @Override
                public AcpTurnPolicy turnPolicy() {
                    return AcpTurnPolicy.AI_NODE;
                }

                @Override
                public void onUsage(TokenUsage usage, String source) {
                    usages.add(usage);
                    sources.add(source);
                }
            };

            AcpClientSideConnection.PromptTurnResult result = connection.prompt(
                    "session-1",
                    "hello",
                    AcpTurnPolicy.AI_NODE,
                    listener,
                    Duration.ofSeconds(2)
            );

            assertEquals("end_turn", result.stopReason());
            assertEquals(1, usages.size());
            assertEquals("acp:session/prompt.usage", sources.getFirst());
            assertEquals(321, usages.getFirst().inputTokens());
            assertEquals(54, usages.getFirst().outputTokens());
            assertEquals(375, usages.getFirst().totalTokens());
            assertEquals(13, usages.getFirst().reasoningOutputTokens());
            assertEquals(8, usages.getFirst().cacheReadInputTokens());
        }
        process.assertNoFailure();
    }

    @Test
    void takeStderrTailReturnsCapturedLinesAndClears() throws Exception {
        FakeAcpProcess process = new FakeAcpProcess(
                objectMapper,
                List.of(),
                "{\"stopReason\":\"end_turn\"}",
                List.of("warn: low disk", "fatal: agent crashed")
        );
        try (AcpClientSideConnection connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper)) {
            connection.prompt(
                    "session-1",
                    "hello",
                    AcpTurnPolicy.AI_NODE,
                    new AcpTurnListener() {
                        @Override
                        public AcpTurnPolicy turnPolicy() {
                            return AcpTurnPolicy.AI_NODE;
                        }
                    },
                    Duration.ofSeconds(2)
            );

            // the fake thread must finish first: takeStderrTail joins the drain only for a dead process
            process.waitFor();
            String tail = connection.takeStderrTail();

            assertEquals("warn: low disk\nfatal: agent crashed", tail);
            assertEquals("", connection.takeStderrTail());
        }
    }

    @Test
    void takeStderrTailKeepsOnlyTheLastLinesBeyondTheCap() throws Exception {
        String dropped = "x".repeat(60_000);
        String kept = "y".repeat(10_000);
        FakeAcpProcess process = new FakeAcpProcess(
                objectMapper,
                List.of(),
                "{\"stopReason\":\"end_turn\"}",
                List.of(dropped, kept)
        );
        try (AcpClientSideConnection connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper)) {
            connection.prompt(
                    "session-1",
                    "hello",
                    AcpTurnPolicy.AI_NODE,
                    new AcpTurnListener() {
                        @Override
                        public AcpTurnPolicy turnPolicy() {
                            return AcpTurnPolicy.AI_NODE;
                        }
                    },
                    Duration.ofSeconds(2)
            );

            process.waitFor();
            assertEquals(kept, connection.takeStderrTail());
        }
    }

    @Test
    void passesTypedMcpServersOnNewAndLoadWithoutChangingSessionResults() throws Exception {
        var process = new ScriptedAcpProcess(objectMapper, List.of(
                """
                {"protocolVersion":1,"agentCapabilities":{"loadSession":true,"mcpCapabilities":{"http":true}}}
                """,
                """
                {"sessionId":"s1","models":{"currentModelId":"fixture-token"}}
                """,
                "{}"));
        List<AcpMcpServer> servers = List.of(
                new AcpMcpServer.Stdio("local", "node", List.of("test server.js", ""),
                        List.of(new AcpMcpServer.Entry("TOKEN", "fixture-token"))),
                new AcpMcpServer.Http("remote", "https://demo.test/mcp",
                        List.of(new AcpMcpServer.Entry("Authorization", "Bearer http-fixture"))));
        var timeout = Duration.ofSeconds(2);
        Map<String, Object> meta = Map.of("claudeCode", Map.of("options", Map.of("settingSources", List.of("user", "project"))));
        try (var connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper, "claude",
                null, null, null, () -> meta)) {
            connection.initialize(timeout);
            var session = connection.newSession(workspaceRoot, servers, timeout);
            assertEquals("fixture-token", session.models().currentModelId());
            connection.loadSession(workspaceRoot, session.sessionId(), servers, timeout);
        }
        process.assertNoFailure();
        assertEquals("session/new", process.method(1));
        assertEquals("session/load", process.method(2));
        assertEquals("s1", process.param(2, "sessionId").asText());
        var expected = objectMapper.readTree("""
                [{"name":"local","command":"node","args":["test server.js",""],"env":[{"name":"TOKEN","value":"fixture-token"}]},
                 {"name":"remote","type":"http","url":"https://demo.test/mcp",
                  "headers":[{"name":"Authorization","value":"Bearer http-fixture"}]}]
                """);
        assertEquals(expected, process.param(1, "mcpServers"));
        assertEquals(expected, process.param(2, "mcpServers"));
        assertEquals(objectMapper.valueToTree(meta), process.param(1, "_meta"));
        assertEquals(objectMapper.valueToTree(meta), process.param(2, "_meta"));
    }

    @Test
    void explicitMismatchedLoadResponseIsNeverAcceptedAsTheRequestedSession() throws Exception {
        var process = new ScriptedAcpProcess(objectMapper, List.of(
                """
                {"protocolVersion":1,"agentCapabilities":{"loadSession":true}}
                """, """
                {"sessionId":"another-session"}
                """));
        var timeout = Duration.ofSeconds(2);
        try (var connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper)) {
            connection.initialize(timeout);
            assertTrue(connection.supportsSessionLoad());
            var failure = assertThrows(AcpRuntimeException.class,
                    () -> connection.loadSession(workspaceRoot, "requested-session", timeout));
            assertEquals("ACP_SESSION_MISMATCH", failure.getErrorCode());
        }
        process.assertNoFailure();
        assertEquals(2, process.requests().size());
    }

    @Test
    void checksMcpCapabilitiesBeforeSendingAndKeepsEmptySessionsCompatible() throws Exception {
        var process = new ScriptedAcpProcess(objectMapper, List.of(
                """
                {"protocolVersion":1,"agentCapabilities":{"loadSession":false,"mcpCapabilities":{"http":false}}}
                """,
                "{\"sessionId\":\"s1\"}", "{}"));
        var timeout = Duration.ofSeconds(2);
        try (var connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper)) {
            connection.initialize(timeout);
            var http = new AcpMcpServer.Http("remote", "https://demo.test/mcp", List.of());
            var stdio = new AcpMcpServer.Stdio("local", "node", List.of(), List.of());
            assertEquals("MCP_CONFIG_MATERIALIZATION_FAILED", assertThrows(AcpRuntimeException.class,
                    () -> connection.newSession(workspaceRoot, List.of(stdio, http), timeout)).getErrorCode());
            assertEquals("MCP_CONFIG_MATERIALIZATION_FAILED", assertThrows(AcpRuntimeException.class,
                    () -> connection.loadSession(workspaceRoot, "s1", List.of(stdio), timeout)).getErrorCode());
            connection.newSession(workspaceRoot, timeout);
            connection.loadSession(workspaceRoot, "s1", timeout);
        }
        process.assertNoFailure();
        assertEquals(3, process.requests().size());
        assertEquals(objectMapper.createArrayNode(), process.param(1, "mcpServers"));
        assertEquals(objectMapper.createArrayNode(), process.param(2, "mcpServers"));
    }

    @Test
    void masksReflectedMcpCredentialsInErrorsStderrAndMalformedFrameLogs() throws Exception {
        var logger = (Logger) LoggerFactory.getLogger(AcpJsonRpcClient.class);
        var previous = logger.getLevel();
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        logger.setLevel(Level.DEBUG);
        var process = new ErrorAcpProcess(objectMapper);
        try (var connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper)) {
            var stdio = new AcpMcpServer.Stdio("local", "node", List.of(),
                    List.of(new AcpMcpServer.Entry("TOKEN", "fixture-secret\"quoted")));
            var failure = assertThrows(AcpRuntimeException.class,
                    () -> connection.newSession(workspaceRoot, List.of(stdio), Duration.ofSeconds(2)));
            process.assertNoFailure();
            assertEquals("ACP_REQUEST_FAILED", failure.getErrorCode());
            assertTrue(failure.getMessage().contains("session unavailable"));
            assertFalse(failure.getMessage().contains("fixture-secret"));
            assertFalse(failure.getDetails().toString().contains("fixture-secret"));
            assertTrue(failure.getDetails().get("agent_error_data").toString().contains("[REDACTED]"));
            assertEquals("failure: [REDACTED]", connection.takeStderrTail());
            assertTrue(events.list.stream().noneMatch(event ->
                    event.getFormattedMessage().contains("fixture-secret") || event.getThrowableProxy() != null));
        } finally {
            logger.setLevel(previous);
            logger.detachAppender(events);
            events.stop();
        }
    }

    @Test
    void newSessionUnwrapsAcpRequestFailure() throws Exception {
        ErrorAcpProcess process = new ErrorAcpProcess(objectMapper);
        try (AcpClientSideConnection connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper)) {
            AcpRuntimeException ex = org.junit.jupiter.api.Assertions.assertThrows(
                    AcpRuntimeException.class,
                    () -> connection.newSession(workspaceRoot, Duration.ofSeconds(2))
            );

            assertEquals("ACP_REQUEST_FAILED", ex.getErrorCode());
            org.junit.jupiter.api.Assertions.assertTrue(ex.getMessage().contains("session unavailable"));
        }
        process.assertNoFailure();
    }

    @Test
    void initializeTimesOutWhenAgentDoesNotReply() throws Exception {
        HangingAcpProcess process = new HangingAcpProcess();
        try (AcpClientSideConnection connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper)) {
            AcpRuntimeException ex = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
                    Duration.ofSeconds(1),
                    () -> org.junit.jupiter.api.Assertions.assertThrows(
                            AcpRuntimeException.class,
                            () -> connection.initialize(Duration.ofMillis(50))
                    )
            );

            assertEquals("ACP_TIMEOUT", ex.getErrorCode());
        }
    }

    @Test
    void newSessionTimesOutWhenAgentDoesNotReply() throws Exception {
        HangingAcpProcess process = new HangingAcpProcess();
        try (AcpClientSideConnection connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper)) {
            AcpRuntimeException ex = org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
                    Duration.ofSeconds(1),
                    () -> org.junit.jupiter.api.Assertions.assertThrows(
                            AcpRuntimeException.class,
                            () -> connection.newSession(workspaceRoot, Duration.ofMillis(50))
                    )
            );

            assertEquals("ACP_TIMEOUT", ex.getErrorCode());
        }
    }

    @Test
    void stopWaitsForAnActiveFileCallbackAndRejectsLateWrites() throws Exception {
        Path target = workspaceRoot.resolve("callback.txt");
        UUID run = UUID.randomUUID();
        var activities = new RunActivityRegistry();
        var inCallback = new CountDownLatch(1);
        var release = new CompletableFuture<Void>();
        var mapper = org.mockito.Mockito.spy(new ObjectMapper());
        org.mockito.Mockito.doAnswer(call -> {
            inCallback.countDown();
            release.join(); // Models a filesystem callback already inside a non-interruptible write.
            Thread.interrupted();
            return call.callRealMethod();
        }).when(mapper).convertValue(org.mockito.ArgumentMatchers.any(JsonNode.class),
                org.mockito.ArgumentMatchers.eq(AcpClientSideConnection.WriteTextFileParams.class));
        var process = new TurnPolicyWriteRequestProcess(objectMapper, target);
        try (var connection = new AcpClientSideConnection(process, workspaceRoot, mapper, null, activities, run);
             var executor = Executors.newSingleThreadExecutor()) {
            var prompt = executor.submit(() -> connection.prompt(
                    "session-1", "first", AcpTurnPolicy.AI_NODE, null, Duration.ofSeconds(5)));
            try {
                assertTrue(inCallback.await(3, TimeUnit.SECONDS));
                var stop = activities.requestStop(run);
                assertFalse(stop.awaitWriters(Duration.ofMillis(50)));
                assertTrue(stop.awaitLaunches(Duration.ofMillis(50)));

                release.complete(null);
                prompt.get(3, TimeUnit.SECONDS);
                assertTrue(stop.awaitWriters(Duration.ofSeconds(1)));
                connection.prompt("session-1", "late", AcpTurnPolicy.AI_NODE, null, Duration.ofSeconds(3));
                assertTrue(process.writeResponses().get(1).has("error"));
                assertEquals("ai", Files.readString(target));
            } finally {
                release.complete(null);
            }
        }
        process.assertNoFailure();
    }

    @Test
    void promptPoliciesAreIsolatedAcrossTurnsOnSameSession() throws Exception {
        Path target = workspaceRoot.resolve("policy.txt");
        TurnPolicyWriteRequestProcess process = new TurnPolicyWriteRequestProcess(objectMapper, target);
        try (AcpClientSideConnection connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper)) {
            AcpTurnListener listener = new AcpTurnListener() {
                @Override
                public AcpTurnPolicy turnPolicy() {
                    return AcpTurnPolicy.AI_NODE;
                }
            };

            connection.prompt("session-1", "ai", AcpTurnPolicy.AI_NODE, listener, Duration.ofSeconds(2));
            connection.prompt("session-1", "ask", AcpTurnPolicy.ASK_AGENT, listener, Duration.ofSeconds(2));
        }

        process.assertNoFailure();
        assertEquals(2, process.writeResponses().size());
        org.junit.jupiter.api.Assertions.assertFalse(process.writeResponses().get(0).has("error"));
        org.junit.jupiter.api.Assertions.assertTrue(process.writeResponses().get(1).has("error"));
        org.junit.jupiter.api.Assertions.assertTrue(
                process.writeResponses().get(1).path("error").path("message").asText("").contains("Ask-agent turns cannot write files")
        );
        assertEquals("ai", Files.readString(target));
    }

    @Test
    void benchmarkCanReadAbsoluteInputsOnlyDuringItsOwnTurn() throws Exception {
        Path judge = Files.createDirectories(workspaceRoot.resolve("judge"));
        Path source = Files.createDirectories(workspaceRoot.resolve("source"));
        Path target = Files.writeString(source.resolve("result.txt"), "reference");
        TurnPolicyWriteRequestProcess process = new TurnPolicyWriteRequestProcess(objectMapper, target, "fs/read_text_file");
        try (AcpClientSideConnection connection = new AcpClientSideConnection(process, judge, objectMapper)) {
            connection.prompt("session-1", "judge", AcpTurnPolicy.AI_NODE, null, Duration.ofSeconds(2), List.of(source));
            connection.prompt("session-1", "ordinary", AcpTurnPolicy.AI_NODE, null, Duration.ofSeconds(2));
        }
        process.assertNoFailure();
        assertEquals("reference", process.writeResponses().get(0).path("result").path("content").asText());
        org.junit.jupiter.api.Assertions.assertTrue(process.writeResponses().get(1).has("error"));
    }

    @ParameterizedTest
    @CsvSource({
            "fs/read_text_file,.codex-home/auth.json",
            "fs/write_text_file,.codex-home/auth.json",
            "fs/read_text_file,alias",
            "fs/write_text_file,alias",
            "fs/write_text_file,external/new/nested.txt"
    })
    void ordinaryRunDeniesFileAccessThroughExternalLinks(String method, String path) throws Exception {
        Path run = workspaceRoot.resolve("run");
        Path source = Files.createDirectory(workspaceRoot.resolve("source"));
        Path auth = Files.writeString(source.resolve("auth.json"), "fixture-only");
        Path home = Files.createDirectories(run.resolve(".codex-home"));
        Files.createSymbolicLink(home.resolve("auth.json"), auth);
        Files.createSymbolicLink(run.resolve("alias"), home.resolve("auth.json"));
        Files.createSymbolicLink(run.resolve("external"), source);
        var process = new TurnPolicyWriteRequestProcess(objectMapper, run.resolve(path), method);
        try (var connection = new AcpClientSideConnection(process, run, objectMapper)) {
            connection.prompt("session-1", "ai", AcpTurnPolicy.AI_NODE, null, Duration.ofSeconds(2));
            connection.prompt("session-1", "ask", AcpTurnPolicy.ASK_AGENT, null, Duration.ofSeconds(2));
        }
        process.assertNoFailure();
        assertEquals(2, process.writeResponses().size());
        for (var response : process.writeResponses()) {
            assertEquals(-32603, response.at("/error/code").asInt());
            assertFalse(response.toString().contains("fixture-only"));
        }
        assertEquals("fixture-only", Files.readString(auth));
        assertFalse(Files.exists(source.resolve("new")));
    }

    @Test
    void createsNestedParentsWithinCurrentWorkspace() throws Exception {
        Path target = workspaceRoot.resolve("new/nested/probe");
        var process = new TurnPolicyWriteRequestProcess(objectMapper, target);
        try (var connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper)) {
            connection.prompt("session-1", "ai", AcpTurnPolicy.AI_NODE, null, Duration.ofSeconds(2));
            connection.prompt("session-1", "ask", AcpTurnPolicy.ASK_AGENT, null, Duration.ofSeconds(2));
        }
        process.assertNoFailure();
        assertEquals("ai", Files.readString(target));
    }

    @Test
    void substitutedWorkspaceCannotGrantAccessToAnotherRun() throws Exception {
        Path run = Files.createDirectory(workspaceRoot.resolve("run"));
        Path neighbor = Files.createDirectory(workspaceRoot.resolve("neighbor"));
        Path target = Files.writeString(neighbor.resolve("probe"), "neighbor");
        var process = new TurnPolicyWriteRequestProcess(objectMapper, run.resolve("probe"));
        try (var connection = new AcpClientSideConnection(process, run, objectMapper)) {
            Files.delete(run);
            Files.createSymbolicLink(run, neighbor);
            connection.prompt("session-1", "ai", AcpTurnPolicy.AI_NODE, null, Duration.ofSeconds(2));
            connection.prompt("session-1", "ask", AcpTurnPolicy.ASK_AGENT, null, Duration.ofSeconds(2));
        }
        process.assertNoFailure();
        assertTrue(process.writeResponses().getFirst().has("error"));
        assertEquals("neighbor", Files.readString(target));
    }

    @Test
    void benchmarkReadsBothInputsByLinkOrAbsolutePathAndWritesOnlyItsResult() throws Exception {
        Path judge = Files.createDirectory(workspaceRoot.resolve("judge"));
        Path reference = Files.createDirectory(workspaceRoot.resolve("base"));
        Path candidate = Files.createDirectory(workspaceRoot.resolve("challenger"));
        var roots = List.of(reference, candidate);
        Files.createSymbolicLink(judge.resolve("reference"), reference);
        Files.createSymbolicLink(judge.resolve("candidate"), candidate);
        for (Path input : roots) {
            Files.writeString(input.resolve("probe"), input.getFileName().toString());
            Path alias = judge.resolve(input.equals(reference) ? "reference" : "candidate");
            for (Path location : List.of(input, alias)) {
                var process = new TurnPolicyWriteRequestProcess(objectMapper, location.resolve("probe"), "fs/read_text_file");
                try (var connection = new AcpClientSideConnection(process, judge, objectMapper)) {
                    connection.prompt("session-1", "judge", AcpTurnPolicy.AI_NODE, null, Duration.ofSeconds(2), roots);
                    connection.prompt("session-1", "ordinary", AcpTurnPolicy.AI_NODE, null, Duration.ofSeconds(2));
                }
                process.assertNoFailure();
                assertEquals(input.getFileName().toString(), process.writeResponses().getFirst().at("/result/content").asText());
                assertTrue(process.writeResponses().getLast().has("error"));
            }
        }
        Path output = judge.resolve("sandbox-probe.json");
        var process = new TurnPolicyWriteRequestProcess(objectMapper, output);
        try (var connection = new AcpClientSideConnection(process, judge, objectMapper)) {
            connection.prompt("session-1", "judge", AcpTurnPolicy.AI_NODE, null, Duration.ofSeconds(2), roots);
            connection.prompt("session-1", "ask", AcpTurnPolicy.ASK_AGENT, null, Duration.ofSeconds(2));
        }
        process.assertNoFailure();
        assertEquals("ai", Files.readString(output));
    }

    @Test
    void benchmarkCannotWriteThroughLinksOrAbsolutePathsIncludingNewFiles() throws Exception {
        Path judge = Files.createDirectories(workspaceRoot.resolve("judge"));
        Path source = Files.createDirectories(workspaceRoot.resolve("source"));
        Path target = Files.writeString(source.resolve("result.txt"), "reference");
        Files.createSymbolicLink(judge.resolve("reference"), source);
        for (Path writeTarget : List.of(target, judge.resolve("reference/result.txt"),
                judge.resolve("reference/new/nested.txt"))) {
            TurnPolicyWriteRequestProcess process = new TurnPolicyWriteRequestProcess(objectMapper, writeTarget);
            try (AcpClientSideConnection connection = new AcpClientSideConnection(process, judge, objectMapper)) {
                connection.prompt("session-1", "judge", AcpTurnPolicy.AI_NODE, null, Duration.ofSeconds(2), List.of(source));
                connection.prompt("session-1", "ask", AcpTurnPolicy.ASK_AGENT, null, Duration.ofSeconds(2));
            }
            process.assertNoFailure();
            org.junit.jupiter.api.Assertions.assertTrue(process.writeResponses().get(0).has("error"));
            org.junit.jupiter.api.Assertions.assertTrue(process.writeResponses().get(0)
                    .path("error").path("message").asText().contains("read-only"));
        }
        assertEquals("reference", Files.readString(target));
        org.junit.jupiter.api.Assertions.assertFalse(Files.exists(source.resolve("new")));
    }

    @Test
    void promptPropagatesListenerFailureAndCancelsSession() throws Exception {
        ListenerFailureProcess process = new ListenerFailureProcess(objectMapper);
        try (AcpClientSideConnection connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper)) {
            AcpTurnListener listener = new AcpTurnListener() {
                @Override
                public AcpTurnPolicy turnPolicy() {
                    return AcpTurnPolicy.ASK_AGENT;
                }

                @Override
                public void onMessage(String chunk) {
                    throw new RuntimeException(new IOException("broken pipe"));
                }
            };

            RuntimeException ex = org.junit.jupiter.api.Assertions.assertThrows(
                    RuntimeException.class,
                    () -> connection.prompt("session-1", "ask", AcpTurnPolicy.ASK_AGENT, listener, Duration.ofSeconds(2))
            );

            org.junit.jupiter.api.Assertions.assertTrue(hasCause(ex, IOException.class));
        }

        process.assertCancelReceived();
        process.assertNoFailure();
    }

    @Test
    void newSessionDerivesModelsFromConfigOptionsAndSetsModelViaSetConfigOption() throws Exception {
        ScriptedAcpProcess process = new ScriptedAcpProcess(objectMapper, List.of(
                """
                {"sessionId":"s1","configOptions":[
                  {"id":"mode","currentValue":"default","options":[]},
                  {"id":"model","currentValue":"opus","options":[
                    {"value":"default","name":"Default (recommended)"},
                    {"value":"sonnet","name":"Sonnet","description":"Custom Sonnet model"}
                  ]}
                ]}
                """,
                "{}"
        ));
        try (AcpClientSideConnection connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper)) {
            AcpClientSideConnection.SessionResult session = connection.newSession(workspaceRoot, Duration.ofSeconds(2));
            assertEquals("s1", session.sessionId());
            assertEquals(2, session.models().availableModels().size());
            assertEquals("default", session.models().availableModels().get(0).modelId());
            assertEquals("sonnet", session.models().availableModels().get(1).modelId());
            assertEquals("Custom Sonnet model", session.models().availableModels().get(1).description());
            assertEquals("opus", session.models().currentModelId());

            connection.setModel("s1", "sonnet", Duration.ofSeconds(2));
        }

        process.assertNoFailure();
        assertEquals(2, process.requests().size());
        assertEquals("session/new", process.method(0));
        assertEquals("session/set_config_option", process.method(1));
        assertEquals("model", process.param(1, "configId").asText());
        assertEquals("sonnet", process.param(1, "value").asText());
        assertEquals("s1", process.param(1, "sessionId").asText());
    }

    @Test
    void setModelPrefersAdvertisedModelOptionWhenLegacyModelsAreAlsoReported() throws Exception {
        ScriptedAcpProcess process = new ScriptedAcpProcess(objectMapper, List.of(
                """
                {"sessionId":"s1",
                 "models":{"availableModels":[{"modelId":"m1","name":"One"}],"currentModelId":"m1"},
                 "configOptions":[
                   {"id":"engine","category":"model","currentValue":"m1","options":[
                     {"group":"provider","name":"Provider","options":[
                       {"value":"m1","name":"One"},{"value":"m2","name":"Two"}
                     ]}
                   ]}
                 ]}
                """,
                "{}"
        ));
        try (var connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper)) {
            var session = connection.newSession(workspaceRoot, Duration.ofSeconds(2));
            connection.setModel(session.sessionId(), "m2", Duration.ofSeconds(2));
            assertEquals("session/set_config_option", process.method(1));
            assertEquals("engine", process.param(1, "configId").asText());
            assertEquals("m2", process.param(1, "value").asText());
            assertEquals(List.of("m1", "m2"), session.models().availableModels().stream()
                    .map(AcpClientSideConnection.ModelInfo::modelId).toList());
        }

        process.assertNoFailure();
    }

    @Test
    void setModelKeepsLegacySessionSetModelWhenOnlyLegacyModelsAreReported() throws Exception {
        ScriptedAcpProcess process = new ScriptedAcpProcess(objectMapper, List.of(
                """
                {"sessionId":"s2","models":{"availableModels":[{"modelId":"m1","name":"One"}],"currentModelId":"m1"}}
                """,
                "{}"
        ));
        try (AcpClientSideConnection connection = new AcpClientSideConnection(process, workspaceRoot, objectMapper)) {
            AcpClientSideConnection.SessionResult session = connection.newSession(workspaceRoot, Duration.ofSeconds(2));
            assertEquals(1, session.models().availableModels().size());
            assertEquals("m1", session.models().currentModelId());

            connection.setModel("s2", "m1", Duration.ofSeconds(2));
        }

        process.assertNoFailure();
        assertEquals("session/set_model", process.method(1));
        assertEquals("m1", process.param(1, "modelId").asText());
    }

    private boolean hasCause(Throwable ex, Class<? extends Throwable> type) {
        Throwable current = ex;
        while (current != null) {
            if (type.isInstance(current)) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static final class HangingAcpProcess extends Process {
        private final PipedOutputStream agentToClient = new PipedOutputStream();
        private final PipedInputStream clientInput;
        private final PipedOutputStream clientToAgent = new PipedOutputStream();
        private final PipedInputStream agentInput;
        private final InputStream stderr = new ByteArrayInputStream(new byte[0]);
        private volatile boolean alive = true;

        HangingAcpProcess() throws IOException {
            clientInput = new PipedInputStream(agentToClient);
            agentInput = new PipedInputStream(clientToAgent);
        }

        @Override
        public OutputStream getOutputStream() {
            return clientToAgent;
        }

        @Override
        public InputStream getInputStream() {
            return clientInput;
        }

        @Override
        public InputStream getErrorStream() {
            return stderr;
        }

        @Override
        public int waitFor() throws InterruptedException {
            while (alive) {
                Thread.sleep(10);
            }
            return 0;
        }

        @Override
        public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
            long deadline = System.nanoTime() + unit.toNanos(timeout);
            while (alive && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            return !alive;
        }

        @Override
        public int exitValue() {
            if (alive) {
                throw new IllegalThreadStateException("fake ACP process still alive");
            }
            return 0;
        }

        @Override
        public void destroy() {
            alive = false;
            try {
                clientToAgent.close();
            } catch (IOException ignored) {
            }
            try {
                agentToClient.close();
            } catch (IOException ignored) {
            }
            try {
                agentInput.close();
            } catch (IOException ignored) {
            }
        }

        @Override
        public boolean isAlive() {
            return alive;
        }

        @Override
        public long pid() {
            return 4343L;
        }
    }

    private static final class FakeAcpProcess extends Process {
        private final ObjectMapper objectMapper;
        private final List<String> updates;
        private final PipedOutputStream agentToClient = new PipedOutputStream();
        private final PipedInputStream clientInput = new PipedInputStream(agentToClient);
        private final PipedOutputStream clientToAgent = new PipedOutputStream();
        private final PipedInputStream agentInput = new PipedInputStream(clientToAgent);
        private final PipedInputStream stderr = new PipedInputStream();
        // Connect before starting either thread so the client cannot read an unconnected pipe.
        private final PipedOutputStream stderrSink = new PipedOutputStream(stderr);
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        private final Thread agentThread;
        private final String promptResult;
        private final List<String> stderrLines;
        private volatile boolean alive = true;

        FakeAcpProcess(ObjectMapper objectMapper) throws IOException {
            this(objectMapper, List.of(
                    """
                    {"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"session-1","update":{"sessionUpdate":"token_usage","usage":{"input_tokens":120,"output_tokens":45,"total_tokens":165}}}}
                    """,
                    """
                    {"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"session-1","update":{"sessionUpdate":"turn_usage","data":{"usage":{"input_tokens":121,"output_tokens":46,"total_tokens":167}}}}}
                    """
            ));
        }

        FakeAcpProcess(ObjectMapper objectMapper, List<String> updates) throws IOException {
            this(objectMapper, updates, """
                    {"stopReason":"end_turn"}
                    """);
        }

        FakeAcpProcess(ObjectMapper objectMapper, List<String> updates, String promptResult) throws IOException {
            this(objectMapper, updates, promptResult, List.of());
        }

        FakeAcpProcess(ObjectMapper objectMapper, List<String> updates, String promptResult, List<String> stderrLines)
                throws IOException {
            this.objectMapper = objectMapper;
            this.updates = updates;
            this.promptResult = promptResult;
            this.stderrLines = stderrLines;
            this.agentThread = new Thread(this::servePrompt, "fake-acp-agent");
            this.agentThread.setDaemon(true);
            this.agentThread.start();
        }

        private void servePrompt() {
            try (stderrSink;
                 BufferedReader reader = new BufferedReader(new InputStreamReader(agentInput, StandardCharsets.UTF_8));
                 BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(agentToClient, StandardCharsets.UTF_8))) {
                String line = reader.readLine();
                JsonNode request = objectMapper.readTree(line);
                long id = request.path("id").asLong();
                for (String update : updates) {
                    writeLine(writer, update);
                }
                for (String errLine : stderrLines) {
                    stderrSink.write((errLine + "\n").getBytes(StandardCharsets.UTF_8));
                }
                stderrSink.flush();
                writeLine(writer, "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":" + promptResult.trim() + "}");
            } catch (Throwable ex) {
                failure.set(ex);
            } finally {
                alive = false;
            }
        }

        private void writeLine(BufferedWriter writer, String value) throws IOException {
            writer.write(value.trim());
            writer.write('\n');
            writer.flush();
        }

        void assertNoFailure() throws Exception {
            agentThread.join(1000);
            Throwable ex = failure.get();
            if (ex instanceof Exception exception) {
                throw exception;
            }
            if (ex != null) {
                throw new AssertionError(ex);
            }
        }

        @Override
        public OutputStream getOutputStream() {
            return clientToAgent;
        }

        @Override
        public InputStream getInputStream() {
            return clientInput;
        }

        @Override
        public InputStream getErrorStream() {
            return stderr;
        }

        @Override
        public int waitFor() throws InterruptedException {
            agentThread.join();
            return 0;
        }

        @Override
        public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
            agentThread.join(unit.toMillis(timeout));
            return !agentThread.isAlive();
        }

        @Override
        public int exitValue() {
            if (alive) {
                throw new IllegalThreadStateException("fake ACP process still alive");
            }
            return 0;
        }

        @Override
        public void destroy() {
            alive = false;
            try {
                clientToAgent.close();
            } catch (IOException ignored) {
            }
            try {
                agentToClient.close();
            } catch (IOException ignored) {
            }
        }

        @Override
        public boolean isAlive() {
            return alive;
        }

        @Override
        public long pid() {
            return 4242L;
        }
    }

    // Serves scripted results for requests in arrival order and records the raw requests.
    private static final class ScriptedAcpProcess extends Process {
        private final ObjectMapper objectMapper;
        private final List<String> results;
        private final List<String> requests = java.util.Collections.synchronizedList(new ArrayList<>());
        private final PipedOutputStream agentToClient = new PipedOutputStream();
        private final PipedInputStream clientInput = new PipedInputStream(agentToClient);
        private final PipedOutputStream clientToAgent = new PipedOutputStream();
        private final PipedInputStream agentInput = new PipedInputStream(clientToAgent);
        private final InputStream stderr = new ByteArrayInputStream(new byte[0]);
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        private final Thread agentThread;
        private volatile boolean alive = true;

        ScriptedAcpProcess(ObjectMapper objectMapper, List<String> results) throws IOException {
            this.objectMapper = objectMapper;
            this.results = results;
            this.agentThread = new Thread(this::serve, "scripted-acp-agent");
            this.agentThread.setDaemon(true);
            this.agentThread.start();
        }

        private void serve() {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(agentInput, StandardCharsets.UTF_8));
                 BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(agentToClient, StandardCharsets.UTF_8))) {
                String line;
                int index = 0;
                while ((line = reader.readLine()) != null) {
                    requests.add(line);
                    JsonNode request = objectMapper.readTree(line);
                    // JSON-RPC framing is line-delimited: compact scripted results so
                    // pretty-printed text blocks don't split one response into many lines.
                    JsonNode result = index < results.size()
                            ? objectMapper.readTree(results.get(index))
                            : objectMapper.createObjectNode();
                    writer.write("{\"jsonrpc\":\"2.0\",\"id\":" + request.path("id").asLong()
                            + ",\"result\":" + objectMapper.writeValueAsString(result) + "}");
                    writer.write('\n');
                    writer.flush();
                    index++;
                }
            } catch (Throwable ex) {
                failure.set(ex);
            } finally {
                alive = false;
            }
        }

        List<String> requests() {
            return requests;
        }

        String method(int index) throws Exception {
            return objectMapper.readTree(requests.get(index)).path("method").asText();
        }

        JsonNode param(int index, String name) throws Exception {
            return objectMapper.readTree(requests.get(index)).path("params").path(name);
        }

        void assertNoFailure() throws Exception {
            agentThread.join(1000);
            Throwable ex = failure.get();
            if (ex instanceof Exception exception) {
                throw exception;
            }
            if (ex != null) {
                throw new AssertionError(ex);
            }
        }

        @Override
        public OutputStream getOutputStream() {
            return clientToAgent;
        }

        @Override
        public InputStream getInputStream() {
            return clientInput;
        }

        @Override
        public InputStream getErrorStream() {
            return stderr;
        }

        @Override
        public int waitFor() throws InterruptedException {
            agentThread.join();
            return 0;
        }

        @Override
        public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
            agentThread.join(unit.toMillis(timeout));
            return !agentThread.isAlive();
        }

        @Override
        public int exitValue() {
            if (alive) {
                throw new IllegalThreadStateException("scripted ACP process still alive");
            }
            return 0;
        }

        @Override
        public void destroy() {
            alive = false;
            try {
                clientToAgent.close();
            } catch (IOException ignored) {
            }
            try {
                agentToClient.close();
            } catch (IOException ignored) {
            }
        }

        @Override
        public boolean isAlive() {
            return alive;
        }

        @Override
        public long pid() {
            return 4243L;
        }
    }

    private static final class ErrorAcpProcess extends Process {
        private final ObjectMapper objectMapper;
        private final PipedOutputStream agentToClient = new PipedOutputStream();
        private final PipedInputStream clientInput = new PipedInputStream(agentToClient);
        private final PipedOutputStream clientToAgent = new PipedOutputStream();
        private final PipedInputStream agentInput = new PipedInputStream(clientToAgent);
        private final PipedInputStream stderr = new PipedInputStream();
        private final PipedOutputStream stderrSink = new PipedOutputStream(stderr);
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        private final Thread agentThread;
        private volatile boolean alive = true;

        ErrorAcpProcess(ObjectMapper objectMapper) throws IOException {
            this.objectMapper = objectMapper;
            this.agentThread = new Thread(this::serveError, "fake-acp-error-agent");
            this.agentThread.setDaemon(true);
            this.agentThread.start();
        }

        private void serveError() {
            try (stderrSink;
                 BufferedReader reader = new BufferedReader(new InputStreamReader(agentInput, StandardCharsets.UTF_8));
                 BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(agentToClient, StandardCharsets.UTF_8))) {
                String line = reader.readLine();
                JsonNode request = objectMapper.readTree(line);
                long id = request.path("id").asLong();
                var response = objectMapper.createObjectNode().put("jsonrpc", "2.0").put("id", id);
                var error = response.putObject("error").put("code", -32000).put("message", "session unavailable");
                var value = request.at("/params/mcpServers/0/env/0/value").textValue();
                if (value != null) {
                    stderrSink.write(("failure: " + value + "\n").getBytes(StandardCharsets.UTF_8));
                    writeLine(writer, "not-json " + value);
                    error.put("message", "session unavailable: " + value);
                    error.set("data", request.get("params"));
                }
                writeLine(writer, response.toString());
            } catch (Throwable ex) {
                failure.set(ex);
            } finally {
                alive = false;
            }
        }

        private void writeLine(BufferedWriter writer, String value) throws IOException {
            writer.write(value);
            writer.write('\n');
            writer.flush();
        }

        void assertNoFailure() throws Exception {
            agentThread.join(1000);
            Throwable ex = failure.get();
            if (ex instanceof Exception exception) {
                throw exception;
            }
            if (ex != null) {
                throw new AssertionError(ex);
            }
        }

        @Override
        public OutputStream getOutputStream() {
            return clientToAgent;
        }

        @Override
        public InputStream getInputStream() {
            return clientInput;
        }

        @Override
        public InputStream getErrorStream() {
            return stderr;
        }

        @Override
        public int waitFor() throws InterruptedException {
            agentThread.join();
            return 0;
        }

        @Override
        public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
            agentThread.join(unit.toMillis(timeout));
            return !agentThread.isAlive();
        }

        @Override
        public int exitValue() {
            if (alive) {
                throw new IllegalThreadStateException("fake ACP process still alive");
            }
            return 0;
        }

        @Override
        public void destroy() {
            alive = false;
            try {
                clientToAgent.close();
            } catch (IOException ignored) {
            }
            try {
                agentToClient.close();
            } catch (IOException ignored) {
            }
        }

        @Override
        public boolean isAlive() {
            return alive;
        }

        @Override
        public long pid() {
            return 4343L;
        }
    }

    private static final class TurnPolicyWriteRequestProcess extends Process {
        private final ObjectMapper objectMapper;
        private final Path target;
        private final String fileMethod;
        private final PipedOutputStream agentToClient = new PipedOutputStream();
        private final PipedInputStream clientInput = new PipedInputStream(agentToClient);
        private final PipedOutputStream clientToAgent = new PipedOutputStream();
        private final PipedInputStream agentInput = new PipedInputStream(clientToAgent);
        private final InputStream stderr = new ByteArrayInputStream(new byte[0]);
        private final List<JsonNode> writeResponses = new CopyOnWriteArrayList<>();
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        private final Thread agentThread;
        private volatile boolean alive = true;

        TurnPolicyWriteRequestProcess(ObjectMapper objectMapper, Path target) throws IOException {
            this(objectMapper, target, "fs/write_text_file");
        }

        TurnPolicyWriteRequestProcess(ObjectMapper objectMapper, Path target, String fileMethod) throws IOException {
            this.objectMapper = objectMapper;
            this.target = target;
            this.fileMethod = fileMethod;
            this.agentThread = new Thread(this::servePrompts, "fake-acp-policy-agent");
            this.agentThread.setDaemon(true);
            this.agentThread.start();
        }

        List<JsonNode> writeResponses() {
            return writeResponses;
        }

        private void servePrompts() {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(agentInput, StandardCharsets.UTF_8));
                 BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(agentToClient, StandardCharsets.UTF_8))) {
                servePrompt(reader, writer, 101L, "ai");
                servePrompt(reader, writer, 102L, "ask");
            } catch (Throwable ex) {
                failure.set(ex);
            } finally {
                alive = false;
            }
        }

        private void servePrompt(BufferedReader reader, BufferedWriter writer, long writeRequestId, String content) throws IOException {
            JsonNode promptRequest = objectMapper.readTree(reader.readLine());
            long promptRequestId = promptRequest.path("id").asLong();
            writeLine(writer, writeRequest(writeRequestId, content));
            writeResponses.add(objectMapper.readTree(reader.readLine()));
            writeLine(writer, "{\"jsonrpc\":\"2.0\",\"id\":" + promptRequestId + ",\"result\":{\"stopReason\":\"end_turn\"}}");
        }

        private String writeRequest(long requestId, String content) throws IOException {
            ObjectNode envelope = objectMapper.createObjectNode();
            envelope.put("jsonrpc", "2.0");
            envelope.put("id", requestId);
            envelope.put("method", fileMethod);
            ObjectNode params = objectMapper.createObjectNode();
            params.put("path", target.toString());
            params.put("content", content);
            envelope.set("params", params);
            return objectMapper.writeValueAsString(envelope);
        }

        private void writeLine(BufferedWriter writer, String value) throws IOException {
            writer.write(value);
            writer.write('\n');
            writer.flush();
        }

        void assertNoFailure() throws Exception {
            agentThread.join(1000);
            Throwable ex = failure.get();
            if (ex instanceof Exception exception) {
                throw exception;
            }
            if (ex != null) {
                throw new AssertionError(ex);
            }
        }

        @Override
        public OutputStream getOutputStream() {
            return clientToAgent;
        }

        @Override
        public InputStream getInputStream() {
            return clientInput;
        }

        @Override
        public InputStream getErrorStream() {
            return stderr;
        }

        @Override
        public int waitFor() throws InterruptedException {
            agentThread.join();
            return 0;
        }

        @Override
        public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
            agentThread.join(unit.toMillis(timeout));
            return !agentThread.isAlive();
        }

        @Override
        public int exitValue() {
            if (alive) {
                throw new IllegalThreadStateException("fake ACP process still alive");
            }
            return 0;
        }

        @Override
        public void destroy() {
            alive = false;
            try {
                clientToAgent.close();
            } catch (IOException ignored) {
            }
            try {
                agentToClient.close();
            } catch (IOException ignored) {
            }
        }

        @Override
        public boolean isAlive() {
            return alive;
        }

        @Override
        public long pid() {
            return 4444L;
        }
    }

    private static final class ListenerFailureProcess extends Process {
        private final ObjectMapper objectMapper;
        private final PipedOutputStream agentToClient = new PipedOutputStream();
        private final PipedInputStream clientInput = new PipedInputStream(agentToClient);
        private final PipedOutputStream clientToAgent = new PipedOutputStream();
        private final PipedInputStream agentInput = new PipedInputStream(clientToAgent);
        private final InputStream stderr = new ByteArrayInputStream(new byte[0]);
        private final AtomicReference<JsonNode> cancelNotification = new AtomicReference<>();
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        private final Thread agentThread;
        private volatile boolean alive = true;

        ListenerFailureProcess(ObjectMapper objectMapper) throws IOException {
            this.objectMapper = objectMapper;
            this.agentThread = new Thread(this::servePrompt, "fake-acp-listener-failure-agent");
            this.agentThread.setDaemon(true);
            this.agentThread.start();
        }

        private void servePrompt() {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(agentInput, StandardCharsets.UTF_8));
                 BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(agentToClient, StandardCharsets.UTF_8))) {
                reader.readLine();
                writeLine(writer, """
                        {"jsonrpc":"2.0","method":"session/update","params":{"sessionId":"session-1","update":{"sessionUpdate":"agent_message_chunk","content":{"type":"text","text":"chunk"}}}}
                        """.trim());
                cancelNotification.set(objectMapper.readTree(reader.readLine()));
            } catch (Throwable ex) {
                failure.set(ex);
            } finally {
                alive = false;
            }
        }

        private void writeLine(BufferedWriter writer, String value) throws IOException {
            writer.write(value);
            writer.write('\n');
            writer.flush();
        }

        void assertCancelReceived() throws Exception {
            agentThread.join(1000);
            JsonNode notification = cancelNotification.get();
            org.junit.jupiter.api.Assertions.assertNotNull(notification);
            assertEquals("session/cancel", notification.path("method").asText());
            assertEquals("session-1", notification.path("params").path("sessionId").asText());
        }

        void assertNoFailure() throws Exception {
            agentThread.join(1000);
            Throwable ex = failure.get();
            if (ex instanceof Exception exception) {
                throw exception;
            }
            if (ex != null) {
                throw new AssertionError(ex);
            }
        }

        @Override
        public OutputStream getOutputStream() {
            return clientToAgent;
        }

        @Override
        public InputStream getInputStream() {
            return clientInput;
        }

        @Override
        public InputStream getErrorStream() {
            return stderr;
        }

        @Override
        public int waitFor() throws InterruptedException {
            agentThread.join();
            return 0;
        }

        @Override
        public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
            agentThread.join(unit.toMillis(timeout));
            return !agentThread.isAlive();
        }

        @Override
        public int exitValue() {
            if (alive) {
                throw new IllegalThreadStateException("fake ACP process still alive");
            }
            return 0;
        }

        @Override
        public void destroy() {
            alive = false;
            try {
                clientToAgent.close();
            } catch (IOException ignored) {
            }
            try {
                agentToClient.close();
            } catch (IOException ignored) {
            }
        }

        @Override
        public boolean isAlive() {
            return alive;
        }

        @Override
        public long pid() {
            return 4545L;
        }
    }
}
