package ru.hgd.sdlc.adapters.internal.worker;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import ru.hgd.sdlc.application.assistant.model.AssistantChatModels;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAcpPort;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;
import ru.hgd.sdlc.application.assistant.service.AssistantConversationOwnership;
import ru.hgd.sdlc.application.assistant.service.AssistantTurnExecution;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

import static ru.hgd.sdlc.adapters.internal.worker.WorkerAssistantConversationRequest.PATH;

@RestController
@RequiredArgsConstructor
@ConditionalOnExpression("'worker' == '${hgsdlc.application.role:standalone}' && ${hgsdlc.worker.schema-v2.enabled:false}")
class WorkerAssistantConversationController {
    private final AssistantConversationOwnership ownership;
    private final AssistantTurnExecution turns;
    private final AssistantAcpPort acp;

    @PostMapping(value = PATH + "chat", consumes = MediaType.APPLICATION_JSON_VALUE)
    AssistantTurnExecution.Reply chat(@PathVariable UUID id, @RequestBody WorkerAssistantConversationRequest request,
            @AuthenticationPrincipal User user) {
        requireActor(user);
        AssistantChatService.validateTurnInput(request.context());
        ownership.requireLocal(id, user, request.identity(), request.context());
        return turns.chat(id, request.context(), request.idempotencyKey(), user);
    }

    @PostMapping(value = PATH + "stream", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_NDJSON_VALUE)
    ResponseEntity<StreamingResponseBody> stream(@PathVariable UUID id,
            @RequestBody WorkerAssistantConversationRequest request, @AuthenticationPrincipal User user) {
        requireActor(user);
        AssistantChatService.validateTurnInput(request.context());
        ownership.requireLocal(id, user, request.identity(), request.context());
        var stream = turns.stream(id, request.context(), request.idempotencyKey(), user);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_NDJSON).body(out -> {
            ownership.requireLocal(id, user, request.identity(), request.context());
            out.flush();
            stream.write(out);
        });
    }

    @PostMapping(value = PATH + "models", consumes = MediaType.APPLICATION_JSON_VALUE)
    AssistantChatModels models(@PathVariable UUID id, @RequestBody WorkerAssistantConversationRequest request,
            @AuthenticationPrincipal User user) {
        requireActor(user);
        ownership.requireLocal(id, user, request.identity(), null);
        return acp.chatModels(id.toString());
    }

    @PostMapping(value = PATH + "evict", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> evict(@PathVariable UUID id, @RequestBody WorkerAssistantConversationRequest request,
            @AuthenticationPrincipal User user) {
        requireActor(user);
        if (!ownership.canEvictDeleted(id, user, request.identity())) {
            throw new RunWorkerUnavailableException("The assigned assistant worker is unavailable");
        }
        acp.evict(id.toString());
        return ResponseEntity.noContent().build();
    }

    private static void requireActor(User user) {
        if (user == null) {
            throw new AccessDeniedException("A user credential is required for worker I/O");
        }
    }
}
