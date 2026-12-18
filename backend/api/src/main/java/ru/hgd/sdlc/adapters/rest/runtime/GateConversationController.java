package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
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
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.GateView;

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
    public List<ChatMessageResponse> getGateChat(
            @PathVariable UUID gateId,
            @AuthenticationPrincipal User user
    ) {
        authorizationService.requireGateRespondSnapshot(gateId, user);
        return history.findMessagesByGateId(gateId).stream()
                .map(message -> new ChatMessageResponse(message.id(), message.role(), message.content(), message.createdAt()))
                .toList();
    }

    @GetMapping("/gates/{gateId}/chat/models")
    public GateChatModelsResponse getGateChatModels(
            @PathVariable UUID gateId,
            @RequestParam(name = "session_id", required = false) String sessionId,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        var gate = authorizationService.requireGateRespondSnapshot(gateId, user);
        GateChatModelStateResult result = conversation.getGateChatModelState(gate.runId(), gateId, sessionId, authorization);
        return toGateChatModelsResponse(result);
    }

    @PostMapping("/gates/{gateId}/ask")
    public AskResponse askGate(
            @PathVariable UUID gateId,
            @RequestBody GateAskRequest request,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        var gate = requireAssistantMutationAccess(gateId, user);
        GateAskResult result = conversation.askGate(gate.runId(), gateId, toGateAskCommand(request), authorization, user);
        return new AskResponse(result.answer());
    }

    @PostMapping(value = "/gates/{gateId}/ask/stream", produces = "application/x-ndjson")
    public ResponseEntity<StreamingResponseBody> askGateStream(
            @PathVariable UUID gateId,
            @RequestBody GateAskRequest request,
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @AuthenticationPrincipal User user
    ) {
        var gate = requireAssistantMutationAccess(gateId, user);
        var command = toGateAskCommand(request);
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
        return authorizationService.requireGateRespondSnapshot(gateId, user);
    }

    private GateAskCommand toGateAskCommand(GateAskRequest request) {
        return new GateAskCommand(request.question(), request.selectedDiff(), request.model(), request.sessionId());
    }

    private GateChatModelsResponse toGateChatModelsResponse(GateChatModelStateResult result) {
        return new GateChatModelsResponse(
                result.availableModels().stream()
                        .map(model -> new ModelResponse(model.modelId(), model.name(), model.description())).toList(),
                result.currentModelId(),
                result.availableSessions().stream().map(session -> new GateChatSessionResponse(
                        session.sessionId(), session.nodeExecutionId(), session.nodeId(), session.attemptNo(),
                        session.startedAt(), session.label())).toList(),
                result.currentSessionId(), result.dedicatedSession());
    }

    public record ChatMessageResponse(
            @JsonProperty("id") UUID id,
            @JsonProperty("role") String role,
            @JsonProperty("content") String content,
            @JsonProperty("created_at") Instant createdAt
    ) {}

    public record GateChatModelsResponse(
            @JsonProperty("available_models") List<ModelResponse> availableModels,
            @JsonProperty("current_model_id") String currentModelId,
            @JsonProperty("available_sessions") List<GateChatSessionResponse> availableSessions,
            @JsonProperty("current_session_id") String currentSessionId,
            @JsonInclude(JsonInclude.Include.NON_DEFAULT)
            @JsonProperty("dedicated_session") boolean dedicatedSession
    ) {}

    public record GateChatSessionResponse(
            @JsonProperty("session_id") String sessionId,
            @JsonProperty("node_execution_id") UUID nodeExecutionId,
            @JsonProperty("node_id") String nodeId,
            @JsonProperty("attempt_no") int attemptNo,
            @JsonProperty("started_at") Instant startedAt,
            @JsonProperty("label") String label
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
            @JsonProperty("session_id") String sessionId
    ) {}

    public record AskResponse(
            @JsonProperty("answer") String answer
    ) {}
}
