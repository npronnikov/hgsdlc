package ru.hgd.sdlc.adapters.rest.assistant;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import ru.hgd.sdlc.application.assistant.service.AssistantEventBus;
import ru.hgd.sdlc.application.assistant.service.AssistantProposalService;
import ru.hgd.sdlc.application.assistant.service.SecretRedactor;
import ru.hgd.sdlc.domain.assistant.AssistantProposalEntity;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
@RestController
@RequestMapping("/api/assistant")
@RequiredArgsConstructor
public class AssistantProposalController {
    static final long SSE_HEARTBEAT_MILLIS = 10_000L;
    /** wf_68069663 #7: one blocking send may hold the single writer thread at most this long. */
    static final long DEFAULT_SEND_STALL_TIMEOUT_MILLIS = 30_000L;
    /** Watchdog tick; small enough that a short deadline injected by tests is honoured promptly. */
    static final long SEND_STALL_WATCHDOG_PERIOD_MILLIS = 200L;

    // The only thread allowed to touch an SSE socket: subscribers merely enqueue, so a
    // wedged client can never stall the publishing request threads (F15).
    private static final ScheduledExecutorService SSE_WRITER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "assistant-sse-writer");
        t.setDaemon(true);
        return t;
    });

    // wf_68069663 #7: SseEmitter.send is a BLOCKING write with no send-side timeout, and
    // SSE_WRITER is a single thread shared by every subscriber. One zero-window client
    // (TCP ACKs arriving, nothing ever read) used to park that thread forever: every event
    // of every user then piled up in the writer's unbounded queue — each queued task
    // pinning its emitter + payload — and the whole SSE streaming stalled cross-user.
    // The watchdog bounds each in-flight send with a deadline and force-completes stalled
    // connections. It must live on its OWN thread: scheduled on SSE_WRITER it would be
    // starved exactly when it is needed (the writer thread is the one that is wedged).
    private static final ScheduledExecutorService SSE_STALL_WATCHDOG = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "assistant-sse-watchdog");
        t.setDaemon(true);
        return t;
    });

    /** Injectable for tests (reflection): deadline for a single send before force-complete. */
    private static volatile long sendStallTimeoutMillis = DEFAULT_SEND_STALL_TIMEOUT_MILLIS;

    /** Live streams with an (optionally) in-flight write; deadline 0 == no write in flight. */
    private static final ConcurrentMap<SseEmitter, Connection> CONNECTIONS = new ConcurrentHashMap<>();

    static {
        SSE_STALL_WATCHDOG.scheduleAtFixedRate(AssistantProposalController::failSendsStalledPastDeadline,
                SEND_STALL_WATCHDOG_PERIOD_MILLIS, SEND_STALL_WATCHDOG_PERIOD_MILLIS, TimeUnit.MILLISECONDS);
    }

    private final AssistantProposalService proposalService;
    private final AssistantEventBus eventBus;
    private final ObjectMapper objectMapper;

    // SseEmitter parks no async worker thread, unlike an endless StreamingResponseBody loop.
    @GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> events(Authentication authentication) {
        User user = authentication != null && authentication.getPrincipal() instanceof User principal
                ? principal : null;
        if (user == null) {
            // Обычный запрос сюда не доходит (anyRequest().authenticated()); это защита от
            // повторной ASYNC-диспетчеризации завершения стрима с уже мёртвой сессией.
            // 204 без тела: в закоммиченный text/event-stream ничего не пишем и конвертер
            // для ApiError не ищем (иначе WARN «Failure in @ExceptionHandler»).
            log.warn("assistant events: no authenticated principal, refusing to subscribe");
            return ResponseEntity.noContent().build();
        }
        // 0L (no container async timeout) on purpose: the servlet async timeout is a hard
        // cap on the WHOLE async request that successful writes do not reset, so any finite
        // value would kill healthy long-lived streams and force reconnect churn. The
        // unbounded send that 0L used to allow is bounded instead by the send-stall
        // watchdog (wf_68069663 #7), while the heartbeat keeps the connection observably
        // alive for the client.
        SseEmitter emitter = new SseEmitter(0L);
        openStream(emitter, user.getId());
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                .header("X-Accel-Buffering", "no")
                .body(emitter);
    }

    @GetMapping("/proposals")
    public List<ProposalResponse> proposals(
            @RequestParam("conversationId") UUID conversationId,
            Authentication authentication) {
        User user = (User) authentication.getPrincipal();
        return proposalService.list(user.getId(), conversationId).stream()
                .map(this::toResponse)
                .toList();
    }

    // Owner-wide PENDING list: rehydrates the client store after a page reload or an SSE
    // reconnect gap — a frame published while disconnected has no replay (F16).
    @GetMapping("/proposals/pending")
    public List<ProposalResponse> pendingProposals(Authentication authentication) {
        User user = (User) authentication.getPrincipal();
        return proposalService.listPending(user.getId()).stream()
                .map(this::toResponse)
                .toList();
    }

    @PostMapping("/proposals/{id}/decide")
    public ProposalResponse decide(
            @PathVariable UUID id,
            @RequestBody DecideRequest request,
            Authentication authentication) {
        User user = (User) authentication.getPrincipal();
        if (request == null || request.action() == null || request.action().isBlank()) {
            throw new ValidationException("action is required");
        }
        boolean accept = switch (request.action().trim().toLowerCase(Locale.ROOT)) {
            case "accept" -> true;
            case "decline" -> false;
            default -> throw new ValidationException("action must be accept or decline");
        };
        return toResponse(proposalService.decide(id, user.getId(), accept));
    }

    private ProposalResponse toResponse(AssistantProposalEntity proposal) {
        return new ProposalResponse(
                proposal.getId().toString(),
                proposal.getConversationId().toString(),
                proposal.getType().wireName(),
                proposal.getTitle(),
                proposal.getDescription(),
                payloadNode(proposal.getPayloadJson()),
                proposal.getStatus().name(),
                proposal.getCreatedAt() == null ? null : proposal.getCreatedAt().toString(),
                proposal.getDecidedAt() == null ? null : proposal.getDecidedAt().toString());
    }

    private JsonNode payloadNode(String payloadJson) {
        try {
            return objectMapper.readTree(SecretRedactor.redactJson(payloadJson));
        } catch (JsonProcessingException ex) {
            return objectMapper.createObjectNode();
        }
    }

    /**
     * Registers one live SSE stream: heartbeat, event-bus subscription, stall-watchdog
     * tracking and cleanup callbacks. Every terminal path (send failure, emitter
     * error/timeout/completion, watchdog force-close) funnels into {@link #close(Connection)}
     * exactly once — the subscriber is always removed from the bus and the heartbeat is
     * always cancelled (wf_68069663 #7, cleanup audit).
     */
    Connection openStream(SseEmitter emitter, UUID userId) {
        Connection connection = new Connection(emitter);
        CONNECTIONS.put(emitter, connection);
        // The compensating setters below cover the microscopic registration race where a
        // concurrent write failure closes the connection before both handles are attached.
        connection.heartbeat(SSE_WRITER.scheduleAtFixedRate(
                () -> write(connection, SseEmitter.event().comment("ping")),
                SSE_HEARTBEAT_MILLIS, SSE_HEARTBEAT_MILLIS, TimeUnit.MILLISECONDS));
        connection.unsubscribe(eventBus.subscribe(userId,
                event -> SSE_WRITER.execute(() -> write(connection,
                        SseEmitter.event().name(event.type().getWireName()).data(event.json())))));
        emitter.onCompletion(() -> close(connection));
        emitter.onError(ex -> close(connection));
        emitter.onTimeout(() -> close(connection));
        SSE_WRITER.execute(() -> write(connection, SseEmitter.event().comment("connected")));
        return connection;
    }

    private static void write(Connection connection, SseEmitter.SseEventBuilder frame) {
        connection.writeStarted(); // arm the stall deadline BEFORE the blocking send
        try {
            connection.emitter.send(frame);
        } catch (IOException | IllegalStateException ex) {
            // dead socket or already-completed emitter — both end this connection;
            // detach first, so cleanup never depends on container callbacks firing
            close(connection);
            connection.emitter.completeWithError(ex);
        } finally {
            connection.writeFinished();
        }
    }

    /** Idempotent terminal cleanup: heartbeat cancelled, subscriber removed, map entry gone. */
    private static void close(Connection connection) {
        if (!connection.closed.compareAndSet(false, true)) {
            return;
        }
        CONNECTIONS.remove(connection.emitter, connection);
        ScheduledFuture<?> heartbeat = connection.heartbeat;
        if (heartbeat != null) {
            heartbeat.cancel(false);
        }
        Runnable unsubscribe = connection.unsubscribe;
        if (unsubscribe != null) {
            unsubscribe.run();
        }
    }

    private static void failSendsStalledPastDeadline() {
        long now = System.currentTimeMillis();
        for (Connection connection : CONNECTIONS.values()) {
            if (!connection.stalledPast(now)) {
                continue;
            }
            log.warn("assistant sse: send stalled over {} ms, force-completing the connection",
                    sendStallTimeoutMillis);
            // Detach on the watchdog thread itself: cancelling the heartbeat and removing
            // the subscriber never touch the emitter, so the watchdog cannot wedge on the
            // send monitor no matter how pathological the client is.
            close(connection);
            forceComplete(connection.emitter);
        }
    }

    /**
     * ResponseBodyEmitter.send/complete are synchronized: while the writer thread sits in a
     * blocked send it HOLDS the emitter monitor, so completeWithError(...) called from the
     * watchdog thread would park the watchdog as well. Force-completion therefore runs on a
     * short-lived daemon thread: in a servlet container completing the async request closes
     * the response, the blocked write then fails with an IOException, the single writer
     * thread resumes draining its queue, and this closer thread exits.
     *
     * <p>Residual risk, honestly: a blocking socket write cannot be interrupted from
     * outside, so if some container did NOT abort blocked writes on async completion, this
     * closer thread would stay parked together with the wedged writer thread — one parked
     * daemon pair per pathological client. Tomcat does abort the write, and the stalled
     * subscriber is already detached above, so it stops feeding the writer queue either way.
     */
    private static void forceComplete(SseEmitter emitter) {
        Thread closer = new Thread(() -> {
            try {
                emitter.completeWithError(new AsyncRequestTimeoutException());
            } catch (RuntimeException ex) {
                log.debug("assistant sse stall force-complete failed: {}", ex.toString());
            }
        }, "assistant-sse-stall-closer");
        closer.setDaemon(true);
        closer.start();
    }

    /** One live SSE stream tracked by the stall watchdog. */
    static final class Connection {
        final SseEmitter emitter;
        private volatile ScheduledFuture<?> heartbeat;
        private volatile Runnable unsubscribe;
        private volatile long writeDeadlineMillis;
        private final AtomicBoolean closed = new AtomicBoolean();

        Connection(SseEmitter emitter) {
            this.emitter = emitter;
        }

        /** Compensates a close() that raced ahead of registration (see openStream). */
        void heartbeat(ScheduledFuture<?> heartbeat) {
            this.heartbeat = heartbeat;
            if (closed.get()) {
                heartbeat.cancel(false);
            }
        }

        /** Compensates a close() that raced ahead of registration (see openStream). */
        void unsubscribe(Runnable unsubscribe) {
            this.unsubscribe = unsubscribe;
            if (closed.get()) {
                unsubscribe.run();
            }
        }

        void writeStarted() {
            writeDeadlineMillis = System.currentTimeMillis() + sendStallTimeoutMillis;
        }

        void writeFinished() {
            writeDeadlineMillis = 0L;
        }

        boolean stalledPast(long now) {
            long deadline = writeDeadlineMillis;
            return deadline > 0L && now > deadline;
        }
    }

    public record DecideRequest(@JsonProperty("action") String action) {}

    public record ProposalResponse(
            @JsonProperty("id") String id,
            @JsonProperty("conversation_id") String conversationId,
            @JsonProperty("type") String type,
            @JsonProperty("title") String title,
            @JsonProperty("description") String description,
            @JsonProperty("payload") JsonNode payload,
            @JsonProperty("status") String status,
            @JsonProperty("created_at") String createdAt,
            @JsonProperty("decided_at") String decidedAt
    ) {}
}
