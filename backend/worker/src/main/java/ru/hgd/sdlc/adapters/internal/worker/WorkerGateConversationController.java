package ru.hgd.sdlc.adapters.internal.worker;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import ru.hgd.sdlc.application.authz.port.in.AuthorizationViews;
import ru.hgd.sdlc.application.execution.command.GateAskCommand;
import ru.hgd.sdlc.application.execution.port.in.GateAssistantMutationAccess;
import ru.hgd.sdlc.application.execution.port.in.GateConversationUseCase;
import ru.hgd.sdlc.application.execution.result.GateAskResult;
import ru.hgd.sdlc.application.execution.result.GatePromptPreview;
import ru.hgd.sdlc.application.execution.result.GateChatModelStateResult;
import ru.hgd.sdlc.domain.auth.User;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.UUID;

import static ru.hgd.sdlc.adapters.internal.worker.WorkerGateConversationRequest.NDJSON;
import static ru.hgd.sdlc.adapters.internal.worker.WorkerGateConversationRequest.PATH;

@RestController
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
public class WorkerGateConversationController {
    private final WorkerRunAccess access;
    private final GateConversationUseCase conversation;
    private final GateAssistantMutationAccess assistantAccess;
    private final AuthorizationViews authorization;
    private final ObjectMapper mapper;

    WorkerGateConversationController(WorkerRunAccess access, GateConversationUseCase conversation,
            GateAssistantMutationAccess assistantAccess, AuthorizationViews authorization, ObjectMapper mapper) {
        this.access = access;
        this.conversation = conversation;
        this.assistantAccess = assistantAccess;
        this.authorization = authorization;
        this.mapper = mapper;
    }

    @PostMapping(value = PATH + "ask", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<GateAskResult> ask(@PathVariable UUID runId, @PathVariable UUID gateId,
            @RequestBody WorkerGateConversationRequest.Ask request, @AuthenticationPrincipal User actor) {
        if (access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor).isEmpty()) {
            return staleOwner();
        }
        requireAskAccess(runId, gateId, actor);
        return ResponseEntity.ok(conversation.askGate(runId, gateId, toCommand(request), null, actor));
    }

    @PostMapping(value = PATH + "ask/stream", consumes = MediaType.APPLICATION_JSON_VALUE, produces = NDJSON)
    ResponseEntity<StreamingResponseBody> askStream(@PathVariable UUID runId, @PathVariable UUID gateId,
            @RequestBody WorkerGateConversationRequest.Ask request, @AuthenticationPrincipal User actor) {
        if (access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor).isEmpty()) {
            return staleOwner();
        }
        requireAskAccess(runId, gateId, actor);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_NDJSON).body(output -> conversation.streamGateAsk(
                runId, gateId, toCommand(request), null, actor, event -> {
                    try {
                        output.write(mapper.writeValueAsBytes(event));
                        output.write('\n');
                        output.flush();
                    } catch (IOException failure) {
                        throw new UncheckedIOException(failure);
                    }
                }));
    }

    @PostMapping(value = PATH + "preview", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<GatePromptPreview> preview(@PathVariable UUID runId, @PathVariable UUID gateId,
            @RequestBody WorkerGateConversationRequest.Ask request, @AuthenticationPrincipal User actor) {
        if (access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor).isEmpty()) {
            return staleOwner();
        }
        requireAskAccess(runId, gateId, actor);
        return ResponseEntity.ok(conversation.preview(runId, gateId, toCommand(request), null, actor));
    }

    @PostMapping(value = PATH + "models", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<GateChatModelStateResult> models(@PathVariable UUID runId, @PathVariable UUID gateId,
            @RequestBody WorkerGateConversationRequest.Models request, @AuthenticationPrincipal User actor) {
        if (access.findOwnedRun(runId, request.workerId(), request.incarnationId(), actor).isEmpty()) {
            return staleOwner();
        }
        access.requireOwnedGate(runId, gateId);
        authorization.requireGateRespondSnapshot(gateId, actor);
        return ResponseEntity.ok(conversation.getGateChatModelState(runId, gateId, null, actor));
    }

    private GateAskCommand toCommand(WorkerGateConversationRequest.Ask request) {
        return new GateAskCommand(request.question(), request.selectedDiff(), request.model(), request.conversationId(), request.key());
    }

    private void requireAskAccess(UUID runId, UUID gateId, User actor) {
        access.requireOwnedGate(runId, gateId);
        assistantAccess.requireAssistantMutationAccess(gateId, actor);
        authorization.requireGateRespondSnapshot(gateId, actor);
    }

    private <T> ResponseEntity<T> staleOwner() {
        return ResponseEntity.status(503).header(WorkerRunWorkspaceRequest.ROUTE_STATUS, WorkerRunWorkspaceRequest.STALE).build();
    }
}
