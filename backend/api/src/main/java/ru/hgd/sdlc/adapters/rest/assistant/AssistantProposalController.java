package ru.hgd.sdlc.adapters.rest.assistant;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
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
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import ru.hgd.sdlc.adapters.http.sse.SseStreamHub;
import ru.hgd.sdlc.application.assistant.service.AssistantProposalService;
import ru.hgd.sdlc.application.assistant.service.AssistantEventBus;
import ru.hgd.sdlc.application.assistant.service.SecretRedactor;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.eventstream.BoundedSseHub;
import ru.hgd.sdlc.domain.assistant.AssistantProposalEntity;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

@RestController
@RequestMapping("/api/assistant")
public class AssistantProposalController {
    private static final Logger log = LoggerFactory.getLogger(AssistantProposalController.class);

    // SSE-механика (writer, heartbeat, stall-watchdog, идемпотентный close) — в хабе;
    // writer-потоки названы "assistant-sse-*" и не смешиваются с чужими стримами.
    private final SseStreamHub sse = SseStreamHub.named("assistant");
    private BoundedSseHub boundedSse;

    private final AssistantProposalService proposalService;
    private final AssistantEventBus eventBus;
    private final ObjectMapper objectMapper;

    @Value(WorkerExecutionMode.V2_EXPRESSION)
    private boolean chatOnly;

    public AssistantProposalController(AssistantProposalService proposalService, AssistantEventBus eventBus,
            ObjectMapper objectMapper) {
        this.proposalService = proposalService;
        this.eventBus = eventBus;
        this.objectMapper = objectMapper;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void configureBoundedSse(@org.springframework.beans.factory.annotation.Qualifier("assistantEventSseHub")
            org.springframework.beans.factory.ObjectProvider<BoundedSseHub> hub) {
        this.boundedSse = hub.getIfAvailable();
    }

    @GetMapping("/capabilities")
    public Capabilities capabilities() {
        return new Capabilities(!chatOnly);
    }

    public record Capabilities(@JsonProperty("proposals_enabled") boolean proposalsEnabled) {}

    // SseEmitter parks no async worker thread, unlike an endless StreamingResponseBody loop.
    @GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> events(Authentication authentication) {
        if (chatOnly) {
            return ResponseEntity.noContent().build();
        }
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
        // unbounded send that 0L used to allow is bounded instead by the hub's send-stall
        // watchdog (wf_68069663 #7), while the heartbeat keeps the connection observably
        // alive for the client.
        SseEmitter emitter = new SseEmitter(0L);
        if (boundedSse == null) {
            openStream(emitter, user.getId());
        } else {
            try {
                openBoundedStream(emitter, user.getId());
            } catch (java.util.concurrent.RejectedExecutionException capacity) {
                return ResponseEntity.status(503).build();
            }
        }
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
     * Один живой стрим: heartbeat/watchdog/cleanup — в {@link SseStreamHub#open}, поверх —
     * подписка шины событий и первый кадр «connected». Отписка шины зарегистрирована через
     * {@link SseStreamHub.Connection#onCancel}: каждый терминальный путь хаба снимает её
     * ровно один раз (wf_68069663 #7, cleanup audit).
     */
    SseStreamHub.Connection openStream(SseEmitter emitter, UUID userId) {
        SseStreamHub.Connection connection = sse.open(emitter);
        connection.onCancel(eventBus.subscribe(userId,
                event -> sse.execute(() -> sse.write(connection,
                        SseEmitter.event().name(event.type().getWireName()).data(event.json()))),
                () -> sse.disconnect(connection)));
        sse.execute(() -> sse.write(connection, SseEmitter.event().comment("connected")));
        return connection;
    }

    private void openBoundedStream(SseEmitter emitter, UUID userId) {
        var connection = boundedSse.open(emitter);
        connection.onCancel(eventBus.subscribe(userId,
                event -> connection.send(boundedSse.jsonFrame(event.type().getWireName(), event.json()), () -> true),
                connection::close));
        connection.send(boundedSse.comment("connected"), () -> true);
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
