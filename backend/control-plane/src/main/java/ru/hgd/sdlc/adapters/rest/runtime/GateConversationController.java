package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.port.in.GateAssistantMutationAccess;
import ru.hgd.sdlc.application.execution.port.in.GateChatHistory;
import ru.hgd.sdlc.application.execution.port.in.GateConversationActions;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GateChatModelStateResult;
import ru.hgd.sdlc.application.execution.result.GatePromptPreview;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.GateView;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.shared.UnprocessableEntityException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api")
public class GateConversationController {
    private final GateConversationActions conversation;
    private final GateChatHistory history;
    private final GateAssistantMutationAccess assistantAccess;
    private final AuthorizationService authorizationService;
    private final ObjectMapper objectMapper;

    public GateConversationController(GateConversationActions conversation, GateChatHistory history,
            GateAssistantMutationAccess assistantAccess, AuthorizationService authorizationService, ObjectMapper objectMapper) {
        this.conversation = conversation;
        this.history = history;
        this.assistantAccess = assistantAccess;
        this.authorizationService = authorizationService;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/gates/{gateId}/chat")
    public ResponseEntity<List<ChatMessageResponse>> getGateChat(
            @PathVariable UUID gateId, @AuthenticationPrincipal User user) {
        var gate = authorizationService.requireGateRespondSnapshot(gateId, user);
        var chat = history.history(gateId, user.getId());
        var response = ResponseEntity.ok().header("X-Chat-Read-Only",
                Boolean.toString(gate.closedAt() != null || gate.gateKind() == GateKind.AI_CLARIFICATION));
        if (chat.conversationId() != null) response.header("X-Conversation-Id", chat.conversationId().toString());
        return response.body(chat.messages().stream()
                .map(m -> new ChatMessageResponse(m.id(), chat.conversationId(), m.role(), m.content(), m.createdAt()))
                .toList());
    }

    @DeleteMapping("/gates/{gateId}/chat/{conversationId}")
    public ResponseEntity<Void> reset(@PathVariable UUID gateId, @PathVariable UUID conversationId,
            @AuthenticationPrincipal User user) {
        requireAssistantMutationAccess(gateId, user);
        history.reset(gateId, user.getId(), conversationId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/gates/{gateId}/chat/preview")
    public GatePromptPreview preview(@PathVariable UUID gateId, @RequestBody GateAskRequest request,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user) {
        var gate = requireAssistantMutationAccess(gateId, user);
        return conversation.preview(gate.runId(), gateId, toGateAskCommand(request, null), authorization, user);
    }

    @GetMapping("/gates/{gateId}/chat/models")
    public GateChatModelsResponse getGateChatModels(
            @PathVariable UUID gateId,
            @RequestParam(name = "session_id", required = false) String sessionId,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        var gate = authorizationService.requireGateRespondSnapshot(gateId, user);
        rejectSessionId(sessionId);
        GateChatModelStateResult result = conversation.getGateChatModelState(gate.runId(), gateId, authorization, user);
        return toGateChatModelsResponse(result);
    }

    @PostMapping("/gates/{gateId}/ask")
    public AskResponse askGate(
            @PathVariable UUID gateId,
            @RequestBody GateAskRequest request,
            @RequestHeader(name = "Idempotency-Key", required = false) String key,
            @RequestParam(name = "session_id", required = false) String sessionId,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        rejectSessionId(sessionId);
        var gate = requireAssistantMutationAccess(gateId, user);
        GateAskResult result = conversation.askGate(gate.runId(), gateId, toGateAskCommand(request, key), authorization, user);
        return new AskResponse(result.answer());
    }

    @PostMapping(value = "/gates/{gateId}/ask/stream", produces = "application/x-ndjson")
    public ResponseEntity<StreamingResponseBody> askGateStream(
            @PathVariable UUID gateId,
            @RequestBody GateAskRequest request,
            @RequestHeader(name = "Idempotency-Key", required = false) String key,
            @RequestParam(name = "session_id", required = false) String sessionId,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        var gate = requireAssistantMutationAccess(gateId, user);
        rejectSessionId(sessionId);
        var command = toGateAskCommand(request, key);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_NDJSON).body(outputStream -> conversation.streamGateAsk(
                gate.runId(), gateId, command, authorization, user,
                event -> {
                    try {
                        outputStream.write(objectMapper.writeValueAsBytes(event));
                        outputStream.write('\n');
                        outputStream.flush();
                    } catch (java.io.IOException ex) {
                        throw new RuntimeException(ex);
                    }
                }
        ));
    }

    private GateView requireAssistantMutationAccess(UUID gateId, User user) {
        assistantAccess.requireAssistantMutationAccess(gateId, user);
        var gate = authorizationService.requireGateRespondSnapshot(gateId, user);
        if (gate.closedAt() != null || gate.gateKind() == GateKind.AI_CLARIFICATION) {
            throw new UnprocessableEntityException("This gate does not allow assistant questions");
        }
        return gate;
    }

    private GateAskCommand toGateAskCommand(GateAskRequest request, String key) {
        rejectSessionId(request.sessionId());
        return new GateAskCommand(request.question(), request.selectedDiff(), request.model(), request.conversationId(), key);
    }

    private void rejectSessionId(String sessionId) {
        if (sessionId != null) throw new ValidationException("Gate chat does not accept session_id");
    }

    private GateChatModelsResponse toGateChatModelsResponse(GateChatModelStateResult result) {
        return new GateChatModelsResponse(
                result.availableModels().stream()
                        .map(model -> new ModelResponse(model.modelId(), model.name(), model.description())).toList(),
                result.currentModelId(), true);
    }

    public record ChatMessageResponse(
            @JsonProperty("id") UUID id,
            @JsonProperty("conversation_id") UUID conversationId,
            @JsonProperty("role") String role,
            @JsonProperty("content") String content,
            @JsonProperty("created_at") Instant createdAt
    ) {}

    public record GateChatModelsResponse(
            @JsonProperty("available_models") List<ModelResponse> availableModels,
            @JsonProperty("current_model_id") String currentModelId,
            @JsonProperty("dedicated_session") boolean dedicatedSession
    ) {}

    public record ModelResponse(
            @JsonProperty("model_id") String modelId,
            @JsonProperty("name") String name,
            @JsonProperty("description") String description
    ) {}

    public record GateAskRequest(
            @JsonProperty("question") String question,
            @JsonProperty("selected_diff") String selectedDiff,
            @JsonProperty("model") String model,
            @JsonProperty("conversation_id") UUID conversationId,
            @JsonProperty("session_id") String sessionId
    ) {}

    public record AskResponse(
            @JsonProperty("answer") String answer
    ) {}
}
