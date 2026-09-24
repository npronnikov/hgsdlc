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
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

@Slf4j
@RestController
@RequestMapping("/api/assistant")
@RequiredArgsConstructor
public class AssistantProposalController {
    static final long SSE_HEARTBEAT_MILLIS = 10_000L;

    // The only thread allowed to touch an SSE socket: subscribers merely enqueue, so a
    // wedged client can never stall the publishing request threads (F15).
    private static final ScheduledExecutorService SSE_WRITER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "assistant-sse-writer");
        t.setDaemon(true);
        return t;
    });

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
        SseEmitter emitter = new SseEmitter(0L);
        ScheduledFuture<?> heartbeat = SSE_WRITER.scheduleAtFixedRate(
                () -> write(emitter, SseEmitter.event().comment("ping")),
                SSE_HEARTBEAT_MILLIS, SSE_HEARTBEAT_MILLIS, TimeUnit.MILLISECONDS);
        Runnable unsubscribe = eventBus.subscribe(user.getId(),
                event -> SSE_WRITER.execute(() -> write(emitter,
                        SseEmitter.event().name(event.type().getWireName()).data(event.json()))));
        emitter.onCompletion(() -> {
            heartbeat.cancel(false);
            unsubscribe.run();
        });
        SSE_WRITER.execute(() -> write(emitter, SseEmitter.event().comment("connected")));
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

    private static void write(SseEmitter emitter, SseEmitter.SseEventBuilder frame) {
        try {
            emitter.send(frame);
        } catch (IOException | IllegalStateException ex) {
            // dead socket or already-completed emitter — both end this connection
            emitter.completeWithError(ex);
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
