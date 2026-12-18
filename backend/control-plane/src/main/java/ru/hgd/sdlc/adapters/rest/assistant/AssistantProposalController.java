package ru.hgd.sdlc.adapters.rest.assistant;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import ru.hgd.sdlc.application.assistant.port.in.AssistantProposals;
import ru.hgd.sdlc.application.assistant.service.SecretRedactor;
import ru.hgd.sdlc.domain.assistant.AssistantProposalEntity;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

@RestController
@RequestMapping("/api/assistant")
public class AssistantProposalController {
    private final AssistantProposals proposalService;
    private final ObjectMapper objectMapper;

    public AssistantProposalController(AssistantProposals proposalService, ObjectMapper objectMapper) {
        this.proposalService = proposalService;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/capabilities")
    public Capabilities capabilities() {
        return new Capabilities(false);
    }

    public record Capabilities(@JsonProperty("proposals_enabled") boolean proposalsEnabled) {}

    @GetMapping(value = "/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<Void> events() {
        return ResponseEntity.noContent().build();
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
