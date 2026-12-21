package ru.hgd.sdlc.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;
import ru.hgd.sdlc.application.assistant.service.AssistantEventBus;
import ru.hgd.sdlc.application.assistant.service.LocalAssistantEventPublisher;
import ru.hgd.sdlc.application.assistant.service.AssistantProposalService;
import ru.hgd.sdlc.application.assistant.service.AssistantNdjson;
import ru.hgd.sdlc.application.assistant.service.AssistantStreamHandler;
import ru.hgd.sdlc.application.assistant.service.AssistantStreamHandler.CancelRunner;
import ru.hgd.sdlc.application.assistant.service.AssistantStreamHandler.StreamTurnRequest;
import ru.hgd.sdlc.application.assistant.service.AssistantStreamHandler.TurnRunner;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantProposalRepository;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.exception.AcpClientGoneException;
import ru.hgd.sdlc.application.execution.exception.AcpClientErrors;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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

    private static final String VALID_BLOCK = """
            {"type":"flow_edit","title":"Add approval gate","description":"Inserts a gate","payload":{"flowId":"11111111-1111-1111-1111-111111111111","yaml":"nodes:\\n  - id: n1\\n"}}""";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private AssistantChatService chatService;
    private AssistantStreamHandler handler;

    @BeforeEach
    void setUp() {
        chatService = mock(AssistantChatService.class);
        AssistantProposalRepository proposalRepository = mock(AssistantProposalRepository.class);
        when(proposalRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        AssistantConversationRepository conversationRepository = mock(AssistantConversationRepository.class);
        var proposals = new AssistantProposalService(proposalRepository, conversationRepository,
                new LocalAssistantEventPublisher(new AssistantEventBus()), objectMapper);
        handler = new AssistantStreamHandler(new AssistantNdjson(objectMapper), chatService, proposals);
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
        // short reply stays under the holdback window mid-stream and is flushed as one message before done
        assertEquals(2, events.length);
        assertEquals("message", events[0].get("type").asText());
        assertEquals("Hello world", events[0].get("text").asText());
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
    void streamTurnReportsTheTerminalLineItWrote() throws Exception {
        UUID conv = UUID.randomUUID();
        TurnRunner failing = (key, prompt, listener) -> {
            throw new AcpRuntimeException("ACP_ASSISTANT_FAILED", "internal boom");
        };
        TurnRunner gone = (key, prompt, listener) -> {
            throw new AcpClientGoneException(new IOException("broken pipe"));
        };

        assertEquals(AssistantStreamHandler.Outcome.DONE, handler.streamTurn(req(new ByteArrayOutputStream(), conv, "hi",
                (key, prompt, listener) -> "end_turn", k -> {})));
        // отключившемуся клиенту терминальной строки не было — журналу нечего сообщать об ошибке
        assertEquals(AssistantStreamHandler.Outcome.DONE, handler.streamTurn(req(new ByteArrayOutputStream(), conv, "hi", gone, k -> {})));

        AssistantStreamHandler.Outcome outcome = handler.streamTurn(req(new ByteArrayOutputStream(), conv, "hi", failing, k -> {}));
        assertEquals("ACP_ASSISTANT_FAILED", outcome.errorCode());
        assertEquals("Assistant failed to respond. Please try again.", outcome.errorMessage());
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

    // ---- SEC-3: outgoing NDJSON redaction with a sliding holdback ----

    @Test
    void secretSplitAcrossChunkBoundaryIsRedactedInStream() throws Exception {
        UUID conv = UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String secret = "sk-ANTHROPICSECRET1234567890";
        TurnRunner runner = (key, prompt, listener) -> {
            listener.onMessage(pad(160) + "sk-ANTHROPICSE");
            listener.onMessage("CRET1234567890");
            listener.onMessage(pad(140));
            return "end_turn";
        };

        handler.streamTurn(req(out, conv, "hi", runner, k -> {}));

        JsonNode[] events = readLines(out);
        String streamed = joinedMessageText(events);
        assertTrue(count(events, "message") >= 2,
                "the secret must be redacted by a mid-stream drain, not only by the terminal flush");
        assertTrue(streamed.contains("[REDACTED:api_key]"));
        assertFalse(streamed.contains(secret), "complete secret must never reach the stream");
        assertFalse(streamed.contains("sk-ANTHROPICSE"), "partial secret prefix must not leak either");
        assertEquals("done", events[events.length - 1].get("type").asText());
    }

    @Test
    void oversizedSingleTokenSecretIsHeldWholeUntilComplete() throws Exception {
        UUID conv = UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        TurnRunner runner = (key, prompt, listener) -> {
            listener.onMessage(pad(140) + "sk-" + "A".repeat(150));
            listener.onMessage("A".repeat(150));
            listener.onMessage(pad(140));
            return "end_turn";
        };

        handler.streamTurn(req(out, conv, "hi", runner, k -> {}));

        String streamed = joinedMessageText(readLines(out));
        assertTrue(streamed.contains("[REDACTED:api_key]"));
        assertFalse(streamed.contains("A".repeat(20)),
                "no fragment of the 300-char key body may stream out unredacted");
    }

    @Test
    void bearerValueArrivingInLaterChunksIsStitchedBeforeEmission() throws Exception {
        UUID conv = UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        TurnRunner runner = (key, prompt, listener) -> {
            listener.onMessage(pad(150) + "Authorization: Bearer tok_" + "v".repeat(100));
            listener.onMessage("v".repeat(100));
            listener.onMessage(pad(140));
            return "end_turn";
        };

        handler.streamTurn(req(out, conv, "hi", runner, k -> {}));

        String streamed = joinedMessageText(readLines(out));
        assertTrue(streamed.contains("[REDACTED:auth_header]"));
        assertFalse(streamed.contains("Bearer tok_"), "the Bearer introducer must not detach from its value");
        assertFalse(streamed.contains("v".repeat(10)), "no fragment of the auth value may leak");
    }

    /**
     * "key : value" (YAML permits the space before the colon): a cut landing in that space used to
     * emit the key alone, and the next slice started at ": value" where no key word precedes the
     * value — sweeping every tail length walks the emission cut across the whole key/separator
     * region, so no alignment may leak the raw value.
     */
    @Test
    void credentialWithSpaceBeforeSeparatorStaysRedactedAtEveryCutAlignment() throws Exception {
        String[][] cases = {
                {"password : hunter2supersecret", "hunter2supersecret", "[REDACTED:password]"},
                {"api_token : n0f0rmatvalue", "n0f0rmatvalue", "[REDACTED:password]"},
                {"MCP_SECRET_1a2b3c4d5e6f7890 : mcpval-abc123", "mcpval-abc123", "[REDACTED:mcp_secret]"}
        };
        for (String[] c : cases) {
            for (int i = 100; i <= 135; i++) {
                final int tailLen = i;
                UUID conv = UUID.randomUUID();
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                TurnRunner runner = (key, prompt, listener) -> {
                    listener.onMessage(pad(140) + " " + c[0] + " " + pad(tailLen));
                    listener.onMessage(pad(140));
                    return "end_turn";
                };

                handler.streamTurn(req(out, conv, "hi", runner, k -> {}));

                String streamed = joinedMessageText(readLines(out));
                assertFalse(streamed.contains(c[1]),
                        "value leaked at tailLen=" + tailLen + " for: " + c[0]);
                assertTrue(streamed.contains(c[2]),
                        "sentinel missing at tailLen=" + tailLen + " for: " + c[0]);
            }
        }
    }

    @Test
    void pemBlockSplitAcrossChunksIsRedactedInStream() throws Exception {
        UUID conv = UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String body = "MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSjAgEAAoIBAQC0";
        TurnRunner runner = (key, prompt, listener) -> {
            listener.onMessage(pad(140) + "-----BEGIN PRIVATE KEY-----\nMIIEvQIBADA");
            listener.onMessage("NBgkqhkiG9w0BAQEFAASCBKcwggSjAgEAAoIBAQC0\n-----END PRIVATE KEY-----\n");
            listener.onMessage(pad(140));
            return "end_turn";
        };

        handler.streamTurn(req(out, conv, "hi", runner, k -> {}));

        JsonNode[] events = readLines(out);
        String streamed = joinedMessageText(events);
        assertTrue(streamed.contains("[REDACTED:private_key]"));
        assertFalse(streamed.contains(body), "PEM body lines must not stream out unredacted");
        assertTrue(count(events, "message") >= 2, "block was drained mid-stream, not only flushed");
    }

    // ---- F12: a ```assistant-proposal block never renders as reply text ----

    @Test
    void proposalBlockNeverStreamsRawAndRendersYamlAtFlush() throws Exception {
        UUID conv = UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String block = "```assistant-proposal\n" + VALID_BLOCK + "\n```";
        TurnRunner runner = (key, prompt, listener) -> {
            listener.onMessage(pad(160) + "before block\n\n" + block.substring(0, 40));
            listener.onMessage(block.substring(40));
            listener.onMessage("\nafter block");
            return "end_turn";
        };

        handler.streamTurn(req(out, conv, "hi", runner, k -> {}));

        JsonNode[] events = readLines(out);
        String streamed = joinedMessageText(events);
        assertTrue(streamed.contains("before block"), "text before the block streams normally");
        assertTrue(streamed.contains("after block"), "tail after the block is flushed");
        assertFalse(streamed.contains("assistant-proposal"), "the fenced block must never render as reply text");
        assertFalse(streamed.contains("11111111-1111"), "the block payload must never stream raw");
        assertTrue(streamed.contains("```yaml\nnodes:\n  - id: n1"));
        assertEquals("done", events[events.length - 1].get("type").asText());
    }

    @Test
    void malformedProposalBlockIsHeldAndReleasedAtFlush() throws Exception {
        UUID conv = UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String broken = "```assistant-proposal\n{not json at all\n```";
        TurnRunner runner = (key, prompt, listener) -> {
            listener.onMessage(pad(160) + "intro\n\n" + broken + "\n");
            return "end_turn";
        };

        handler.streamTurn(req(out, conv, "hi", runner, k -> {}));

        String streamed = joinedMessageText(readLines(out));
        assertTrue(streamed.contains(broken), "a malformed block stays visible (never silently swallowed)");
    }

    @Test
    void erroredTurnFlushesValidProposalBlockRawLikeTheStoredRow() throws Exception {
        UUID conv = UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String block = "```assistant-proposal\n" + VALID_BLOCK + "\n```";
        TurnRunner runner = (key, prompt, listener) -> {
            listener.onMessage(pad(160) + "intro\n\n" + block.substring(0, 40));
            listener.onMessage(block.substring(40));
            throw new AcpRuntimeException("ACP_ASSISTANT_FAILED", "x");
        };

        handler.streamTurn(req(out, conv, "hi", runner, k -> {}));

        String streamed = joinedMessageText(readLines(out));
        ArgumentCaptor<String> persisted = ArgumentCaptor.forClass(String.class);
        verify(chatService).saveAgentReply(eq(conv), persisted.capture(), eq(true), eq("stream-key"));
        assertTrue(persisted.getValue().contains(block),
                "errorFlag=true row keeps the block inline (saveAgentReply skips extraction)");
        assertTrue(streamed.contains(block),
                "the flush must show what the error row stores — stripping here would hide text that reappears raw after reload");
    }

    @Test
    void clientGoneFlushStillRendersValidProposalBlockLikeTheStoredPartial() throws Exception {
        UUID conv = UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String block = "```assistant-proposal\n" + VALID_BLOCK + "\n```";
        TurnRunner runner = (key, prompt, listener) -> {
            listener.onMessage(pad(160) + "intro\n\n" + block.substring(0, 40));
            listener.onMessage(block.substring(40));
            throw new AcpClientGoneException(new IOException("broken pipe"));
        };

        handler.streamTurn(req(out, conv, "hi", runner, k -> {}));

        String streamed = joinedMessageText(readLines(out));
        assertFalse(streamed.contains("assistant-proposal"),
                "a client-gone partial persists errorFlag=false, so the flush renders the suggestion");
        assertTrue(streamed.contains("```yaml\nnodes:\n  - id: n1"));
        verify(chatService).saveAgentReply(eq(conv), anyString(), eq(false), eq("stream-key"));
    }

    @Test
    void shortReplyWithSecretIsFlushedRedactedBeforeDone() throws Exception {
        UUID conv = UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String secret = "ghp_" + "B".repeat(36);
        TurnRunner runner = (key, prompt, listener) -> {
            listener.onMessage("here is your token " + secret);
            return "end_turn";
        };

        handler.streamTurn(req(out, conv, "hi", runner, k -> {}));

        JsonNode[] events = readLines(out);
        assertEquals(2, events.length);
        assertEquals("message", events[0].get("type").asText(),
                "holdback tail must be flushed as a message BEFORE done");
        assertTrue(events[0].get("text").asText().contains("[REDACTED:github_token]"));
        assertFalse(events[0].get("text").asText().contains(secret));
        assertEquals("done", events[1].get("type").asText());
    }

    @Test
    void emitCachedReplyRedactsSecretsInReplayedMessage() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String token = "glpat-" + "C".repeat(24);

        handler.emitCachedReply(out, "cached reply mentioning " + token);

        JsonNode[] events = readLines(out);
        assertEquals(2, events.length);
        assertEquals("message", events[0].get("type").asText());
        assertTrue(events[0].get("text").asText().contains("[REDACTED:gitlab_token]"));
        assertFalse(events[0].get("text").asText().contains(token));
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

        AcpRuntimeException safe = AcpClientErrors.rewrapForClient(leaky);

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
        AcpRuntimeException safe = AcpClientErrors.rewrapForClient(
                new IllegalStateException("boom: /tmp/secret leak"));

        assertEquals("acp_error", safe.getErrorCode());
        assertFalse(safe.getMessage().contains("/tmp/secret"));
        assertFalse(safe.getMessage().contains("boom"));
    }

    @Test
    void safeErrorDetailDerivesOnlyFromStructuredAgentFields() {
        // Agent-originated JSON-RPC fields (set by AcpJsonRpcClient) DO surface as detail…
        AcpRuntimeException agentError = new AcpRuntimeException(
                "ACP_REQUEST_FAILED",
                "ACP agent error -32603: Internal error",
                Map.of("agent_error_code", -32603, "agent_error_message", "Internal error"));
        assertEquals("ACP agent error -32603: Internal error",
                AssistantStreamHandler.safeErrorDetail(agentError));

        // …but the raw exception message NEVER does: for other codes it may embed
        // launch command / workspace / OS text (same #5 contract as the message itself).
        AcpRuntimeException leaky = new AcpRuntimeException(
                "ACP_PROCESS_START_FAILED",
                "Failed to start: claude --api-key=XYZ /tmp/secret-ws");
        assertEquals("", AssistantStreamHandler.safeErrorDetail(leaky));

        // No structured details at all → no client-facing detail.
        assertEquals("", AssistantStreamHandler.safeErrorDetail(
                new IllegalStateException("boom: /tmp/secret leak")));
    }

    @Test
    void errorMessageMapCoversEveryThrownAcpCode() throws IOException {
        Set<String> thrown = thrownAcpCodesFromSources();
        assertFalse(thrown.isEmpty(),
                "source scan must discover thrown AcpRuntimeException codes (check the resolved source root)");

        Set<String> missing = new TreeSet<>();
        for (String code : thrown) {
            if (!AcpClientErrors.safeErrorCodes().contains(code)) {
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
        assertFalse(AcpClientErrors.safeErrorCodes().contains("ACP_AGENT_TIMEOUT"),
                "ACP_AGENT_TIMEOUT is dead (no throw site) and must not be in the map");
        assertTrue(AcpClientErrors.safeErrorCodes().contains("ACP_TIMEOUT"),
                "ACP_TIMEOUT is thrown by AcpClientSideConnection.await and must be in the map");
        assertTrue(AcpClientErrors.safeErrorCodes().contains("ACP_CALL_FAILED"),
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

    /** Inert filler (words + spaces, no secret-shaped bytes) pushing text past the 128-char holdback window. */
    private static String pad(int len) {
        StringBuilder sb = new StringBuilder(len + 8);
        while (sb.length() < len) {
            sb.append("lorem ipsum dolor sit amet ");
        }
        sb.setLength(len);
        return sb.toString();
    }

    private static String joinedMessageText(JsonNode[] events) {
        StringBuilder sb = new StringBuilder();
        for (JsonNode e : events) {
            if ("message".equals(e.get("type").asText())) {
                sb.append(e.get("text").asText());
            }
        }
        return sb.toString();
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
        Path backend = backendRoot();
        Set<String> codes = new TreeSet<>();
        List<Path> sources = new ArrayList<>(List.of(backend.resolve("standalone/src/main/java"),
                backend.resolve("runtime-composition/src/main/java"), backend.resolve("control-plane/src/main/java"),
                backend.resolve("worker/src/main/java"), backend.resolve("shared-kernel/src/main/java"),
                backend.resolve("event-stream/src/main/java")));
        try (Stream<Path> domains = Files.find(backend.resolve("modules"), 8,
                (path, attrs) -> attrs.isDirectory() && path.endsWith("src/main/java"))) {
            sources.addAll(domains.toList());
        }
        for (Path source : sources) {
            try (Stream<Path> paths = Files.walk(source)) {
                for (Path path : paths.filter(file -> file.toString().endsWith(".java")).toList()) {
                    String text = Files.readString(path);
                    collect(text, NEW_ACP_CODE, codes);
                    collect(text, ERROR_CODE_CONSTANT, codes);
                    collect(text, SUPER_ACP_CODE, codes);
                }
            }
        }
        return codes;
    }

    private static void collect(String text, Pattern pattern, Set<String> into) {
        Matcher m = pattern.matcher(text);
        while (m.find()) {
            into.add(m.group(1));
        }
    }

    private static Path backendRoot() {
        Path cwd = Paths.get(".").toAbsolutePath().normalize();
        for (Path candidate : List.of(cwd, cwd.resolve("backend"))) {
            if (Files.isDirectory(candidate.resolve("standalone/src/main/java"))) {
                return candidate;
            }
        }
        throw new IllegalStateException("could not locate backend sources from " + cwd);
    }
}
