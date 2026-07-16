package ru.hgd.sdlc.adapters.plugin.agent.acp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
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
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;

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

    private static final class FakeAcpProcess extends Process {
        private final ObjectMapper objectMapper;
        private final List<String> updates;
        private final PipedOutputStream agentToClient = new PipedOutputStream();
        private final PipedInputStream clientInput = new PipedInputStream(agentToClient);
        private final PipedOutputStream clientToAgent = new PipedOutputStream();
        private final PipedInputStream agentInput = new PipedInputStream(clientToAgent);
        private final InputStream stderr = new ByteArrayInputStream(new byte[0]);
        private final AtomicReference<Throwable> failure = new AtomicReference<>();
        private final Thread agentThread;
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
            this.objectMapper = objectMapper;
            this.updates = updates;
            this.agentThread = new Thread(this::servePrompt, "fake-acp-agent");
            this.agentThread.setDaemon(true);
            this.agentThread.start();
        }

        private void servePrompt() {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(agentInput, StandardCharsets.UTF_8));
                 BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(agentToClient, StandardCharsets.UTF_8))) {
                String line = reader.readLine();
                JsonNode request = objectMapper.readTree(line);
                long id = request.path("id").asLong();
                for (String update : updates) {
                    writeLine(writer, update);
                }
                writeLine(writer, "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"result\":{\"stopReason\":\"end_turn\"}}");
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
}
