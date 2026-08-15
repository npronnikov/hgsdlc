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
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import ru.hgd.sdlc.application.assistant.service.AssistantEventBus;
import ru.hgd.sdlc.application.assistant.service.AssistantProposalService;
import ru.hgd.sdlc.application.assistant.service.SecretRedactor;
import ru.hgd.sdlc.domain.assistant.AssistantProposalEntity;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

@Slf4j
@RestController
@RequestMapping("/api/assistant")
@RequiredArgsConstructor
public class AssistantProposalController {
    static final long SSE_HEARTBEAT_MILLIS = 10_000L;
    static final int MAX_QUEUED_FRAMES = 128;

    private final AssistantProposalService proposalService;
    private final AssistantEventBus eventBus;
    private final ObjectMapper objectMapper;

    @GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<StreamingResponseBody> events(Authentication authentication) {
        User user = (User) authentication.getPrincipal();
        UUID userId = user.getId();
        StreamingResponseBody body = out -> {
            BlockingQueue<AssistantEventBus.Event> frames = new LinkedBlockingQueue<>();
            Runnable unsubscribe = eventBus.subscribe(userId, frames::offer);
            try {
                writeComment(out, "connected");
                while (true) {
                    AssistantEventBus.Event event = frames.poll(SSE_HEARTBEAT_MILLIS, TimeUnit.MILLISECONDS);
                    if (event == null) {
                        writeComment(out, "ping");
                    } else {
                        writeFrame(out, event);
                    }
                    if (frames.size() > MAX_QUEUED_FRAMES) {
                        return;
                    }
                }
            } catch (IOException | InterruptedException ex) {
                // socket died or the container is closing the async worker — both end this connection
                if (ex instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
            } finally {
                unsubscribe.run();
            }
        };
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .header(HttpHeaders.CACHE_CONTROL, "no-cache")
                .header("X-Accel-Buffering", "no")
                .body(body);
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

    private static void writeFrame(OutputStream out, AssistantEventBus.Event event) throws IOException {
        synchronized (out) {
            out.write(("event: " + event.type().getWireName() + "\ndata: " + event.json() + "\n\n")
                    .getBytes(StandardCharsets.UTF_8));
            out.flush();
        }
    }

    private static void writeComment(OutputStream out, String comment) throws IOException {
        synchronized (out) {
            out.write((": " + comment + "\n\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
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
