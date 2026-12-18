package ru.hgd.sdlc.assistant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import ru.hgd.sdlc.adapters.plugin.assistant.AssistantAcpAdapter;
import ru.hgd.sdlc.adapters.rest.assistant.AssistantController;
import ru.hgd.sdlc.adapters.rest.assistant.AssistantStreamController;
import ru.hgd.sdlc.application.assistant.model.AssistantChatModels;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationAccess;
import org.springframework.test.util.ReflectionTestUtils;
import ru.hgd.sdlc.application.assistant.model.TurnContext;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationRepository;
import ru.hgd.sdlc.application.assistant.port.out.AssistantProposalRepository;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;
import ru.hgd.sdlc.application.assistant.service.AssistantNdjson;
import ru.hgd.sdlc.application.assistant.service.AssistantEventBus;
import ru.hgd.sdlc.application.assistant.service.LocalAssistantEventPublisher;
import ru.hgd.sdlc.application.assistant.service.AssistantProposalService;
import ru.hgd.sdlc.application.assistant.service.AssistantStreamHandler;
import ru.hgd.sdlc.application.assistant.service.AssistantTurnExecution;
import ru.hgd.sdlc.application.assistant.service.ContextDedup;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.domain.auth.User;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Regression coverage for the streaming-orchestration surface at the REST
 * controller boundary (#3): the controller bean is wired directly (NOT via
 * MockMvc — MockMvc does not wait for the {@link StreamingResponseBody} async
 * worker, see the project's streaming-mockmvc gotcha), a scripted fake
 * {@link AssistantAcpAdapter} drives the ACP turn, and the NDJSON stream is
 * materialized via {@code body.writeTo(ByteArrayOutputStream)}. Golden asserts
 * pin the wire format that the frontend floor depends on: {@code message} and
 * {@code done} each appear exactly once, pings are present during a long turn,
 * and a failure yields exactly one {@code error} line. A latch-driven scenario
 * pins the exactly-once persist across the turn-completion vs heartbeat-fail
 * race (the {@link AssistantStreamHandlerTest} pins the handler in isolation;
 * this test pins the controller→handler→adapter wiring end-to-end).
 */
class AssistantControllerTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private AssistantAcpAdapter adapter;
    private AssistantChatService chatService;
    private AssistantStreamHandler streamHandler;
    private AssistantController controller;
    private AssistantConversationAccess access;
    private AssistantConversationAccess.OwnerAddress owner;
    private AssistantStreamController streamController;

    private UUID userId;
    private User user;
    private Authentication auth;

    @BeforeEach
    void setUp() {
        adapter = mock(AssistantAcpAdapter.class);
        chatService = mock(AssistantChatService.class);
        AssistantProposalRepository proposalRepository = mock(AssistantProposalRepository.class);
        when(proposalRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        AssistantConversationRepository conversationRepository = mock(AssistantConversationRepository.class);
        var ndjson = new AssistantNdjson(objectMapper);
        var proposals = new AssistantProposalService(proposalRepository, conversationRepository,
                new LocalAssistantEventPublisher(new AssistantEventBus()), objectMapper);
        org.springframework.test.util.ReflectionTestUtils.setField(proposals, "chatOnly", true);
        streamHandler = new AssistantStreamHandler(ndjson, chatService, proposals);
        var turns = new AssistantTurnExecution(adapter, chatService, streamHandler,
                mock(ru.hgd.sdlc.application.assistant.port.out.AssistantTurnAuthorization.class),
                mock(ru.hgd.sdlc.application.assistant.service.BenchmarkAssistantArtifacts.class));
        ReflectionTestUtils.setField(turns, "owned", true);
        owner = new AssistantConversationAccess.OwnerAddress(
                new AssistantConversationAccess.OwnerIdentity("assistant-worker", UUID.randomUUID()), null);
        access = mock(AssistantConversationAccess.class);
        when(access.bind(any(), any(), any())).thenReturn(owner);
        when(access.ownerForModels(any(), any())).thenReturn(Optional.of(owner));
        controller = new AssistantController(adapter, chatService, Optional.of(turns));
        ReflectionTestUtils.setField(controller, "ownership", access);
        streamController = new AssistantStreamController(Optional.of(access), Optional.empty(), Optional.of(turns), ndjson);

        userId = UUID.randomUUID();
        user = User.builder().id(userId).build();
        auth = mock(Authentication.class);
        when(auth.getPrincipal()).thenReturn(user);

        // resolveWarmth() resolves a freshly-created (cold) session by default
        // (#6: warmth is derived atomically from acquire(), not a separate
        // hasAliveSession probe) and the per-user turn is admitted (#11).
        when(adapter.acquire(anyString())).thenReturn(new TurnContext(mock(ContextDedup.class), true));
        when(adapter.tryAcquireUserTurn(anyString())).thenReturn(true);
        // No idempotency replay / no racing reservation: the turn always runs.
        when(chatService.findIdempotentReply(any(), any())).thenReturn(Optional.empty());
        when(chatService.persistOwnedUserMessage(any(), any(), anyString(), any())).thenReturn(Optional.empty());
        when(chatService.buildPromptWithHistory(any(), any(), any(), anyBoolean(), any()))
                .thenReturn("composed prompt");
    }

    @AfterEach
    void tearDown() throws Exception {
        // The handler allocates a heartbeat ScheduledThreadPool(max(proc*2,8)) in
        // its constructor; @PreDestroy shutdown() is package-visible and does not
        // fire in a plain unit test (no Spring context), so release the pool
        // explicitly to avoid stacking ~8 idle daemon threads per test.
        if (streamHandler != null) {
            var shutdown = AssistantStreamHandler.class.getDeclaredMethod("shutdown");
            shutdown.setAccessible(true);
            shutdown.invoke(streamHandler);
        }
    }

    @Test
    void chatStreamHappyPathEmitsMessageAndDoneExactlyOnceAndPersistsOnce() throws Exception {
        UUID conv = UUID.randomUUID();
        scriptAdapterTurn("Hello", " world", "end_turn");
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        StreamingResponseBody body = streamController.chatStream(
                conv, context("Hello assistant", AssistantScreen.RUN_CONSOLE), null, auth).getBody();
        body.writeTo(out);

        JsonNode[] events = readLines(out);
        // SEC-3: a reply shorter than the redaction holdback window is flushed
        // as one coalesced message before done (chunks are append-only to the client).
        assertEquals(1, count(events, "message"), "short reply flushed as one coalesced message");
        assertEquals("Hello world", events[0].get("text").asText());
        assertEquals(1, count(events, "done"), "done emitted exactly once");
        assertEquals(0, count(events, "error"), "no error on the happy path");
        assertEquals("done", events[events.length - 1].get("type").asText(),
                "done must be the terminal (last) line");
        verify(chatService, times(1)).saveAgentReply(eq(conv), anyString(), eq(false), any());
    }

    @Test
    void chatStreamWritesPingHeartbeatsDuringLongTurnWithoutInterleavingAfterTerminal() throws Exception {
        UUID conv = UUID.randomUUID();
        // Emulate a long turn: the heartbeat fires at ~750ms; sleep past TWO
        // heartbeat intervals so at least one ping reliably lands between the
        // chunk and the terminal done (2x margin guards against CI scheduling
        // jitter on the shared heartbeat pool).
        when(adapter.askStreaming(anyString(), anyString(), nullable(String.class), any())).thenAnswer(inv -> {
            AcpTurnListener listener = inv.getArgument(3);
            listener.onMessage("thinking");
            Thread.sleep(1500);
            return "end_turn";
        });
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        StreamingResponseBody body = streamController.chatStream(
                conv, context("why is my run queued?", AssistantScreen.RUN_CONSOLE), null, auth).getBody();
        body.writeTo(out);

        JsonNode[] events = readLines(out);
        assertTrue(count(events, "ping") >= 1,
                "heartbeat ping must be present during a turn longer than HEARTBEAT_INTERVAL");
        assertEquals(1, count(events, "done"));
        assertEquals("done", events[events.length - 1].get("type").asText(),
                "no ping may interleave AFTER the terminal line");
    }

    @Test
    void chatStreamAcpFailureEmitsExactlyOneErrorLineAndPersistsErrorFlaggedOnce() throws Exception {
        UUID conv = UUID.randomUUID();
        when(adapter.askStreaming(anyString(), anyString(), nullable(String.class), any()))
                .thenThrow(new AcpRuntimeException("ACP_ASSISTANT_FAILED", "internal boom"));
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        StreamingResponseBody body = streamController.chatStream(
                conv, context("do something", AssistantScreen.RUN_CONSOLE), null, auth).getBody();
        body.writeTo(out);

        JsonNode[] events = readLines(out);
        assertEquals(1, count(events, "error"), "exactly one error line on failure");
        assertEquals(0, count(events, "done"), "no done on the failure path");
        JsonNode error = lastOf(events, "error");
        assertEquals("ACP_ASSISTANT_FAILED", error.get("code").asText());
        assertEquals("Assistant failed to respond. Please try again.",
                error.get("message").asText(),
                "client-facing message is the whitelisted text, never the raw root cause");
        assertEquals("error", events[events.length - 1].get("type").asText(),
                "error is the terminal (last) line");
        verify(chatService, times(1)).saveAgentReply(eq(conv), anyString(), eq(true), any());
    }

    @Test
    void chatStreamBlankMessageReturnsSingleValidationErrorLine() throws Exception {
        UUID conv = UUID.randomUUID();
        ByteArrayOutputStream out = new ByteArrayOutputStream();

        StreamingResponseBody body = streamController.chatStream(
                conv, context("   ", AssistantScreen.RUN_CONSOLE), null, auth).getBody();
        body.writeTo(out);

        JsonNode[] events = readLines(out);
        assertEquals(1, events.length, "blank message emits exactly one line");
        assertEquals("error", events[0].get("type").asText());
        assertEquals("validation_error", events[0].get("code").asText());
        // No agent turn taken for a blank message.
        verify(chatService, never()).saveAgentReply(any(), anyString(), anyBoolean(), any());
    }

    /**
     * Idempotency replay over the stream (#5): an {@code Idempotency-Key} whose
     * SUCCESS agent reply is already persisted must short-circuit BEFORE warmth
     * resolution / prompt composition / the agent turn — the stream replays the
     * cached reply (message + done) and the agent is never invoked.
     */
    @Test
    void chatStreamIdempotencyReplayEmitsCachedReplyWithoutRunningAgent() throws Exception {
        UUID conv = UUID.randomUUID();
        when(chatService.findIdempotentReply(any(), any())).thenReturn(Optional.of("cached answer"));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        StreamingResponseBody body = streamController.chatStream(
                conv, context("same question", AssistantScreen.RUN_CONSOLE), "idem-key", auth).getBody();
        body.writeTo(out);

        JsonNode[] events = readLines(out);
        assertEquals(1, count(events, "message"), "replay emits the cached reply as a single message");
        assertEquals("cached answer", events[0].get("text").asText());
        assertEquals(1, count(events, "done"), "replay terminates with done");
        assertEquals(0, count(events, "error"), "no error on the replay path");
        assertEquals(0, count(events, "ping"), "no turn runs -> no heartbeat");
        assertEquals("done", events[events.length - 1].get("type").asText());
        verify(adapter, never()).askStreaming(anyString(), anyString(), nullable(String.class), any());
        verify(chatService, never()).saveAgentReply(any(), anyString(), anyBoolean(), any());
        // Replay short-circuits before warmth/prompt/persistOwnedUserMessage, so the
        // reservation is not touched and the agent is not started.
        verify(chatService, never()).persistOwnedUserMessage(any(), any(), anyString(), any());
    }

    /**
     * Raced idempotency reservation over the stream (#5): a concurrent turn
     * already reserved the key with a SUCCESS reply — {@code persistOwnedUserMessage}
     * hits the UNIQUE conflict and returns the cached answer. The stream must
     * replay it (message + done) and NOT re-run the agent. Distinct from the
     * replay probe above: this path runs AFTER warmth resolution + prompt
     * composition, covering the "agent not started because a sibling turn
     * already answered" case.
     */
    @Test
    void chatStreamRacedReservationEmitsCachedReplyWithoutRunningAgent() throws Exception {
        UUID conv = UUID.randomUUID();
        // findIdempotentReply misses (sibling had not committed when we probed);
        // the collision surfaces inside persistOwnedUserMessage.
        when(chatService.persistOwnedUserMessage(any(), any(), anyString(), any())).thenReturn(Optional.of("raced answer"));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        StreamingResponseBody body = streamController.chatStream(
                conv, context("concurrent question", AssistantScreen.RUN_CONSOLE), "idem-key", auth).getBody();
        body.writeTo(out);

        JsonNode[] events = readLines(out);
        assertEquals(1, count(events, "message"), "raced reservation replays the sibling reply as one message");
        assertEquals("raced answer", events[0].get("text").asText());
        assertEquals(1, count(events, "done"));
        assertEquals(0, count(events, "error"));
        assertEquals("done", events[events.length - 1].get("type").asText());
        verify(chatService, times(1)).persistOwnedUserMessage(any(), any(), anyString(), any());
        verify(adapter, never()).askStreaming(anyString(), anyString(), nullable(String.class), any());
        verify(chatService, never()).saveAgentReply(any(), anyString(), anyBoolean(), any());
    }

    /**
     * Latch-driven heartbeat↔turn handoff: the agent turn is mid-flight (blocked
     * on a latch) when a heartbeat tick tries to write a ping to a now-broken
     * socket, flips {@code clientGone}, cancels the turn, and the turn then
     * completes on the same broken socket. The gone-branch must persist the
     * partial reply exactly once — as real agent text (errorFlag=false), not a
     * terminal error line.
     *
     * <p>Scope note (honest about what is exercised): this drives the
     * heartbeat→clientGone→cancel bridge and the single persist in the gone
     * branch. {@code persistOnce}'s CAS guard has exactly one reachable
     * call-site on the turn thread (try XOR catch); the heartbeat thread only
     * writes pings and cancels — it never persists — so a CAS-contested
     * double-persist is NOT reachable in the current design. A double-persist
     * race would need a future path where the heartbeat/getOffline also
     * persists, at which point a dedicated scenario should be added.
     */
    @Test
    void chatStreamHeartbeatDeadSocketCancellationPersistsPartialReplyOnce() throws Exception {
        UUID conv = UUID.randomUUID();
        CountDownLatch turnBlocked = new CountDownLatch(1);
        CountDownLatch releaseTurn = new CountDownLatch(1);
        AtomicBoolean cancelCalled = new AtomicBoolean(false);

        // The agent emits one chunk, then blocks until the heartbeat failure is
        // observed; after release every write to the stream is broken, so the
        // follow-up chunk surfaces as a client-gone exception.
        when(adapter.askStreaming(anyString(), anyString(), nullable(String.class), any())).thenAnswer(inv -> {
            AcpTurnListener listener = inv.getArgument(3);
            listener.onMessage("half answer");
            turnBlocked.countDown();
            // The cancelRunner below flips the stream to failing; wait for it.
            assertTrue(releaseTurn.await(5, TimeUnit.SECONDS),
                    "test harness must release the turn once the heartbeat failure is observed");
            listener.onMessage("tail"); // write now broken -> AcpClientGoneException
            return "end_turn";
        });

        FaultingOutputStream out = new FaultingOutputStream(new ByteArrayOutputStream());
        // Wire the controller's cancelRunner (key -> adapter.cancel) to flag the
        // heartbeat-driven cancellation. Stubbed up-front so the race can never
        // fire the cancel before the stub is in place.
        doAnswer(inv -> {
            cancelCalled.set(true);
            return null;
        }).when(adapter).cancel(anyString());
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            pool.submit(() -> {
                try {
                    StreamingResponseBody body = streamController.chatStream(
                            conv, context("long turn", AssistantScreen.RUN_CONSOLE), null, auth).getBody();
                    body.writeTo(out);
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }
                return null;
            });

            // Wait until the agent is mid-turn and its first chunk has landed.
            assertTrue(turnBlocked.await(5, TimeUnit.SECONDS), "agent turn must reach its in-flight block");
            // Break the socket so the next heartbeat tick detects a dead client.
            out.failOnWrite();
            // The controller wires cancelRunner -> adapter.cancel; record each
            // heartbeat-driven cancellation so the race outcome is observable.
            // Poll (heartbeat fires @750ms) until the dead-socket is detected.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
            while (!cancelCalled.get() && System.nanoTime() < deadline) {
                Thread.sleep(50);
            }
            assertTrue(cancelCalled.get(),
                    "heartbeat must detect the broken socket and invoke cancelRunner");

            releaseTurn.countDown();
        } finally {
            pool.shutdown();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS), "turn task must finish");
        }

        // The gone branch persists the partial reply exactly once as real agent
        // text (errorFlag=false); the heartbeat thread writes pings + cancels but
        // never persists, so there is a single reachable persist call-site.
        verify(chatService, times(1)).saveAgentReply(eq(conv), anyString(), eq(false), any());
    }

    /** F12: the sync response must return the persisted (redacted, proposal-stripped) text, not the raw reply. */
    @Test
    void chatSyncLiveReplyReturnsPersistedTextAsDisplayed() {
        UUID conv = UUID.randomUUID();
        when(adapter.ask(anyString(), anyString(), nullable(String.class))).thenReturn("raw agent reply");
        when(chatService.saveAgentReply(any(), anyString(), any())).thenReturn("persisted text");

        AssistantController.ChatResponse response = controller.chat(
                conv, context("hi", AssistantScreen.RUN_CONSOLE), null, auth);

        assertEquals("persisted text", response.reply());
    }

    /** Chat-mode model selector data: the endpoint maps the session's models and keeps the owner check. */
    @Test
    void chatModelsReturnsSessionModelsAfterOwnerCheck() {
        UUID conv = UUID.randomUUID();
        when(adapter.chatModels(conv.toString())).thenReturn(new AssistantChatModels(
                List.of(new AssistantChatModels.Model("qwen-max", "Qwen Max", "flagship")),
                "qwen-max"));

        AssistantController.ChatModelsResponse response = controller.chatModels(conv, auth);

        verify(access).ownerForModels(conv, user);
        verify(access).requireLocal(conv, user, owner.identity(), null);
        assertEquals(1, response.availableModels().size());
        assertEquals("qwen-max", response.availableModels().get(0).modelId());
        assertEquals("Qwen Max", response.availableModels().get(0).name());
        assertEquals("qwen-max", response.currentModelId());
    }

    /** No live session yet (it spawns on the first turn): the selector gets an empty list, not an error. */
    @Test
    void chatModelsEmptyWhenNoSessionYet() {
        UUID conv = UUID.randomUUID();
        when(adapter.chatModels(conv.toString())).thenReturn(AssistantChatModels.empty());

        AssistantController.ChatModelsResponse response = controller.chatModels(conv, auth);

        assertTrue(response.availableModels().isEmpty());
        assertNull(response.currentModelId());
    }

    @Test
    void unplacedConversationModelsAreEmptyWithoutAccessingAcp() {
        UUID conv = UUID.randomUUID();
        when(access.ownerForModels(conv, user)).thenReturn(Optional.empty());

        var response = controller.chatModels(conv, auth);

        assertTrue(response.availableModels().isEmpty());
        assertNull(response.currentModelId());
        verify(adapter, never()).chatModels(anyString());
        verify(access, never()).requireLocal(any(), any(), any(), any());
    }

    /** Chat-open catalog endpoint: maps the shared catalog without touching any conversation. */
    @Test
    void chatModelCatalogMapsSharedCatalog() {
        when(adapter.chatModelCatalog()).thenReturn(new AssistantChatModels(
                List.of(new AssistantChatModels.Model("qwen-max", "Qwen Max", "flagship")),
                "qwen-max"));

        AssistantController.ChatModelsResponse response = controller.chatModelCatalog();

        assertEquals(1, response.availableModels().size());
        assertEquals("qwen-max", response.availableModels().get(0).modelId());
        assertEquals("qwen-max", response.currentModelId());
    }

    /** Catalog unavailable (agent offline): the selector gets an empty list, not an error page. */
    @Test
    void chatModelCatalogEmptyWhenAdapterDegraded() {
        when(adapter.chatModelCatalog()).thenReturn(AssistantChatModels.empty());

        AssistantController.ChatModelsResponse response = controller.chatModelCatalog();

        assertTrue(response.availableModels().isEmpty());
        assertNull(response.currentModelId());
    }

    /** The ChatContext model selection is forwarded to the ACP turn (chat-mode selector). */
    @Test
    void chatStreamForwardsSelectedModelToAdapter() throws Exception {
        UUID conv = UUID.randomUUID();
        scriptAdapterTurn("ok", " done", "end_turn");
        ChatContext ctx = new ChatContext("hi",
                new ChatContext.UiContext(AssistantScreen.RUN_CONSOLE, "/run", "stub", null),
                null, List.of(), "qwen-max");

        StreamingResponseBody body = streamController.chatStream(conv, ctx, null, auth).getBody();
        body.writeTo(new ByteArrayOutputStream());

        verify(adapter).askStreaming(eq(conv.toString()), anyString(), eq("qwen-max"), any());
    }

    // ---- harness helpers ----

    private void scriptAdapterTurn(String chunk1, String chunk2, String stopReason) {
        when(adapter.askStreaming(anyString(), anyString(), nullable(String.class), any())).thenAnswer(inv -> {
            AcpTurnListener listener = inv.getArgument(3);
            listener.onMessage(chunk1);
            listener.onMessage(chunk2);
            return stopReason;
        });
    }

    private ChatContext context(String message, AssistantScreen screen) {
        return new ChatContext(message,
                new ChatContext.UiContext(screen, "/run", "stub", null), null);
    }

    private JsonNode[] readLines(ByteArrayOutputStream out) throws Exception {
        String raw = out.toString();
        assertTrue(!raw.isBlank(), "stream produced no NDJSON output");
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

    private static JsonNode lastOf(JsonNode[] events, String type) {
        JsonNode found = null;
        for (JsonNode e : events) {
            if (type.equals(e.get("type").asText())) {
                found = e;
            }
        }
        return found;
    }

    /**
     * OutputStream wrapper that records into a backing buffer until
     * {@link #failOnWrite()} is called, after which every write throws
     * {@link IOException} — emulating a client-closed socket so the heartbeat
     * tick observes a broken pipe and trips the cancellation bridge.
     */
    private static final class FaultingOutputStream extends OutputStream {
        private final ByteArrayOutputStream delegate;
        private volatile boolean failing;

        FaultingOutputStream(ByteArrayOutputStream delegate) {
            this.delegate = delegate;
        }

        void failOnWrite() {
            this.failing = true;
        }

        private void breakIfFailing() throws IOException {
            if (failing) {
                throw new IOException("broken pipe (client gone)");
            }
        }

        @Override
        public void write(int b) throws IOException {
            breakIfFailing();
            delegate.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            breakIfFailing();
            delegate.write(b, off, len);
        }

        @Override
        public void flush() throws IOException {
            delegate.flush();
        }

        @Override
        public String toString() {
            return delegate.toString();
        }
    }
}
