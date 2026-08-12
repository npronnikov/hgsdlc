package ru.hgd.sdlc.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;
import ru.hgd.sdlc.application.assistant.service.AssistantStreamHandler;
import ru.hgd.sdlc.application.assistant.service.AssistantStreamHandler.CancelRunner;
import ru.hgd.sdlc.application.assistant.service.AssistantStreamHandler.StreamTurnRequest;
import ru.hgd.sdlc.application.assistant.service.AssistantStreamHandler.TurnRunner;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.exception.AcpClientGoneException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Deterministic tests for {@link AssistantStreamHandler}: the NDJSON terminal
 * contract (done/error exactly once, persist_failed emitted BEFORE the
 * terminal), the exactly-once persist guard, the error-flag routing and the
 * cached-replay / client-gone paths. Drives the handler directly with a scripted
 * {@link TurnRunner} and a {@link ByteArrayOutputStream} — MockMvc does not wait
 * for the streaming async worker, so it cannot exercise this.
 *
 * <p>Heartbeat ping timing is intentionally not asserted here (the heartbeat
 * fires on a real scheduled executor at ~750ms); the terminal-ordering and
 * exactly-once invariants — the surfaces these fixes touched — are pinned.
 */
class AssistantStreamHandlerTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private AssistantChatService chatService;
    private AssistantStreamHandler handler;

    @BeforeEach
    void setUp() {
        chatService = mock(AssistantChatService.class);
        handler = new AssistantStreamHandler(objectMapper, chatService);
    }

    @Test
    void successEmitsMessagesAndExactlyOneDoneAndPersistsOnce() throws Exception {
        UUID conv = UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        TurnRunner runner = (key, prompt, listener) -> {
            listener.onMessage("Hello");
            listener.onMessage(" world");
            return "end_turn";
        };

        handler.streamTurn(req(out, conv, "hi", runner, k -> {}));

        JsonNode[] events = readLines(out);
        assertEquals("message", events[0].get("type").asText());
        assertEquals("Hello", events[0].get("text").asText());
        assertEquals("message", events[1].get("type").asText());
        assertEquals(" world", events[1].get("text").asText());
        assertEquals("done", events[events.length - 1].get("type").asText(),
                "done must be the terminal (last) line");
        assertEquals(1, count(events, "done"), "done emitted exactly once");
        assertEquals(0, count(events, "error"));
        assertEquals(0, count(events, "persist_failed"));
        verify(chatService, times(1)).saveAgentReply(eq(conv), anyString(), eq(false), eq("stream-key"));
    }

    @Test
    void failureEmitsExactlyOneErrorWithSafeMessage() throws Exception {
        UUID conv = UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        TurnRunner runner = (key, prompt, listener) -> {
            throw new AcpRuntimeException("ACP_ASSISTANT_FAILED", "internal boom");
        };

        handler.streamTurn(req(out, conv, "hi", runner, k -> {}));

        JsonNode[] events = readLines(out);
        assertEquals(1, count(events, "error"), "error emitted exactly once");
        assertEquals(0, count(events, "done"));
        JsonNode error = lastOf(events, "error");
        assertEquals("ACP_ASSISTANT_FAILED", error.get("code").asText());
        assertEquals("Assistant failed to respond. Please try again.",
                error.get("message").asText(),
                "client-facing message must be the whitelisted text, never the raw root cause");
        // error path -> error-flagged reply (excluded from idempotency cache).
        verify(chatService, times(1)).saveAgentReply(eq(conv), anyString(), eq(true), eq("stream-key"));
    }

    @Test
    void persistFailedEmittedBeforeTerminalDone() throws Exception {
        UUID conv = UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        doThrow(new RuntimeException("db down"))
                .when(chatService).saveAgentReply(eq(conv), anyString(), anyBoolean(), anyString());
        TurnRunner runner = (key, prompt, listener) -> {
            listener.onMessage("partial");
            return "end_turn";
        };

        handler.streamTurn(req(out, conv, "hi", runner, k -> {}));

        JsonNode[] events = readLines(out);
        int persistIdx = indexOf(events, "persist_failed");
        int doneIdx = indexOf(events, "done");
        assertTrue(persistIdx >= 0, "persist_failed must be emitted");
        assertTrue(doneIdx >= 0, "done must still terminate the stream");
        assertTrue(persistIdx < doneIdx,
                "persist_failed must precede done so a client that stops at done still saw it");
        assertEquals(events.length - 1, doneIdx, "done is the last line");
    }

    @Test
    void persistFailedEmittedBeforeTerminalError() throws Exception {
        UUID conv = UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        doThrow(new RuntimeException("db down"))
                .when(chatService).saveAgentReply(eq(conv), anyString(), anyBoolean(), anyString());
        TurnRunner runner = (key, prompt, listener) -> {
            throw new AcpRuntimeException("ACP_ASSISTANT_FAILED", "x");
        };

        handler.streamTurn(req(out, conv, "hi", runner, k -> {}));

        JsonNode[] events = readLines(out);
        int persistIdx = indexOf(events, "persist_failed");
        int errorIdx = indexOf(events, "error");
        assertTrue(persistIdx >= 0 && errorIdx >= 0);
        assertTrue(persistIdx < errorIdx, "persist_failed must precede the terminal error");
        assertEquals(events.length - 1, errorIdx, "error is the last line");
    }

    @Test
    void clientGonePersistsPartialWithTagAndNoErrorLine() throws Exception {
        UUID conv = UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        TurnRunner runner = (key, prompt, listener) -> {
            listener.onMessage("half answer");
            throw new AcpClientGoneException(new IOException("broken pipe"));
        };

        handler.streamTurn(req(out, conv, "hi", runner, k -> {}));

        JsonNode[] events = readLines(out);
        assertEquals(0, count(events, "error"),
                "a client-gone turn must NOT emit an error line (client already disconnected)");
        // partial real text -> NOT error-flagged (cacheable), tagged interrupted.
        verify(chatService, times(1)).saveAgentReply(eq(conv), anyString(), eq(false), eq("stream-key"));
    }

    @Test
    void emitCachedReplyReplaysMessageThenDone() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        handler.emitCachedReply(out, "cached agent reply");

        JsonNode[] events = readLines(out);
        assertEquals(2, events.length);
        assertEquals("message", events[0].get("type").asText());
        assertEquals("cached agent reply", events[0].get("text").asText());
        assertEquals("done", events[1].get("type").asText());
    }

    @Test
    void writeErrorEmitsSingleErrorLine() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        handler.writeError(out, "validation_error", "message is required");

        JsonNode[] events = readLines(out);
        assertEquals(1, events.length);
        assertEquals("error", events[0].get("type").asText());
        assertEquals("validation_error", events[0].get("code").asText());
    }

    @Test
    void interruptedNoteMarkerIsPresent() {
        assertFalse(AssistantStreamHandler.INTERRUPTED_NOTE.isBlank());
    }

    // ---- #5d: no raw cause leak + ERROR_MESSAGES coverage ----

    @Test
    void rewrapForClientNeverLeaksRawCauseText() {
        // Raw ACP message is built from the cause and may carry launch command / temp workspace / OS text.
        AcpRuntimeException leaky = new AcpRuntimeException(
                "ACP_ASSISTANT_FAILED",
                "Assistant session failed: /tmp/secret-ws claude --api-key=XYZ");
        leaky.initCause(new RuntimeException("Command failed: /tmp/secret-ws claude --api-key=XYZ"));

        AcpRuntimeException safe = AssistantStreamHandler.rewrapForClient(leaky);

        assertEquals("ACP_ASSISTANT_FAILED", safe.getErrorCode());
        assertNotEquals(leaky.getMessage(), safe.getMessage(),
                "rewrap must not echo the raw cause-built message");
        assertFalse(safe.getMessage().contains("/tmp/secret-ws"),
                "client message must not contain the temp workspace path");
        assertFalse(safe.getMessage().contains("XYZ"),
                "client message must not contain credential text");
        assertFalse(safe.getMessage().contains("claude"),
                "client message must not contain the launch command");
        assertEquals("Assistant failed to respond. Please try again.", safe.getMessage(),
                "message must be the whitelisted text");
        assertNotNull(safe.getCause(),
                "root cause preserved for server-side logs (never reaches the client response)");
    }

    @Test
    void rewrapForClientFallsBackSafelyForNonAcpException() {
        AcpRuntimeException safe = AssistantStreamHandler.rewrapForClient(
                new IllegalStateException("boom: /tmp/secret leak"));

        assertEquals("acp_error", safe.getErrorCode());
        assertFalse(safe.getMessage().contains("/tmp/secret"));
        assertFalse(safe.getMessage().contains("boom"));
    }

    @Test
    void errorMessageMapCoversEveryThrownAcpCode() throws IOException {
        Set<String> thrown = thrownAcpCodesFromSources();
        assertFalse(thrown.isEmpty(),
                "source scan must discover thrown AcpRuntimeException codes (check the resolved source root)");

        Set<String> missing = new TreeSet<>();
        for (String code : thrown) {
            if (!AssistantStreamHandler.safeErrorCodes().contains(code)) {
                missing.add(code);
            }
        }
        assertTrue(missing.isEmpty(),
                "ERROR_MESSAGES must cover every thrown AcpRuntimeException code so safeErrorMessage never "
                        + "falls through to the raw message; missing entries for: " + missing);
    }

    @Test
    void errorMessageMapHasNoDeadEntries() {
        // ACP_AGENT_TIMEOUT was dead (nothing throws it) and ACP_TIMEOUT was missing — guard against regression.
        assertFalse(AssistantStreamHandler.safeErrorCodes().contains("ACP_AGENT_TIMEOUT"),
                "ACP_AGENT_TIMEOUT is dead (no throw site) and must not be in the map");
        assertTrue(AssistantStreamHandler.safeErrorCodes().contains("ACP_TIMEOUT"),
                "ACP_TIMEOUT is thrown by AcpClientSideConnection.await and must be in the map");
        assertTrue(AssistantStreamHandler.safeErrorCodes().contains("ACP_CALL_FAILED"),
                "ACP_CALL_FAILED is thrown by AcpClientSideConnection.await and must be in the map");
    }

    // ---- helpers ----

    private StreamTurnRequest req(
            ByteArrayOutputStream out, UUID conv, String userMessage,
            TurnRunner runner, CancelRunner cancel) {
        return new StreamTurnRequest(
                out,
                "session-key",
                "composed prompt",
                conv,
                userMessage,
                UUID.randomUUID(),
                AssistantScreen.RUN_CONSOLE,
                List.of(),
                System.nanoTime(),
                "stream-key",
                runner,
                cancel);
    }

    private JsonNode[] readLines(ByteArrayOutputStream out) throws Exception {
        String raw = out.toString();
        assertFalse(raw.isBlank(), "stream produced no NDJSON output");
        String[] lines = raw.split("\n");
        JsonNode[] events = new JsonNode[lines.length];
        for (int i = 0; i < lines.length; i++) {
            events[i] = objectMapper.readTree(lines[i]);
        }
        return events;
    }

    private static long count(JsonNode[] events, String type) {
        long n = 0;
        for (JsonNode e : events) {
            if (type.equals(e.get("type").asText())) {
                n++;
            }
        }
        return n;
    }

    private static int indexOf(JsonNode[] events, String type) {
        for (int i = 0; i < events.length; i++) {
            if (type.equals(events[i].get("type").asText())) {
                return i;
            }
        }
        return -1;
    }

    private static JsonNode lastOf(JsonNode[] events, String type) {
        JsonNode found = null;
        for (JsonNode e : events) {
            if (type.equals(e.get("type").asText())) {
                found = e;
            }
        }
        return found;
    }

    // ---- ERROR_MESSAGES coverage scan (#5d) ----

    private static final Pattern NEW_ACP_CODE =
            Pattern.compile("new AcpRuntimeException\\(\\s*\"([A-Z][A-Z0-9_]*)\"");
    private static final Pattern ERROR_CODE_CONSTANT =
            Pattern.compile("ERROR_CODE\\s*=\\s*\"([A-Z][A-Z0-9_]*)\"");
    // Catches an AcpRuntimeException subclass that hardcodes its code via super("ACP_...") instead of
    // an ERROR_CODE constant (the convention today) — so a missing map entry for such a code fails the test.
    private static final Pattern SUPER_ACP_CODE =
            Pattern.compile("super\\(\\s*\"(ACP_[A-Z0-9_]*)\"");

    /** Collect every ACP error code thrown in main sources (literal ctor, ERROR_CODE constants, and subclass super() literals). */
    private static Set<String> thrownAcpCodesFromSources() throws IOException {
        Path root = backendSourceRoot();
        Set<String> codes = new TreeSet<>();
        try (Stream<Path> paths = Files.walk(root)) {
            paths.filter(p -> p.toString().endsWith(".java")).forEach(p -> {
                try {
                    String text = Files.readString(p);
                    collect(text, NEW_ACP_CODE, codes);
                    collect(text, ERROR_CODE_CONSTANT, codes);
                    collect(text, SUPER_ACP_CODE, codes);
                } catch (IOException ignored) {
                    // skip unreadable files
                }
            });
        }
        return codes;
    }

    private static void collect(String text, Pattern pattern, Set<String> into) {
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            into.add(m.group(1));
        }
    }

    /** Resolve backend/src/main/java from several plausible CWDs (gradle runs with CWD = backend/). */
    private static Path backendSourceRoot() {
        Path cwd = Paths.get(".").toAbsolutePath();
        Path[] candidates = {
                Paths.get("src/main/java"),
                cwd.resolve("src/main/java"),
                cwd.resolve("backend/src/main/java"),
                cwd.getParent() == null ? cwd : cwd.getParent().resolve("backend/src/main/java")
        };
        for (Path c : candidates) {
            if (Files.isDirectory(c)) {
                return c;
            }
        }
        throw new IllegalStateException("could not locate backend/src/main/java from " + cwd);
    }
}
