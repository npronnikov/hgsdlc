package ru.hgd.sdlc.adapters.internal.worker;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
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
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationAccess;
import ru.hgd.sdlc.application.assistant.port.in.AssistantTurns;
import ru.hgd.sdlc.application.assistant.port.in.AssistantContexts;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAcpPort;
import ru.hgd.sdlc.application.assistant.service.AssistantTurnInput;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

import static ru.hgd.sdlc.adapters.internal.worker.WorkerAssistantConversationRequest.PATH;

@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
public class WorkerAssistantConversationController {
    private final AssistantConversationAccess ownership;
    private final AssistantTurns turns;
    private final AssistantAcpPort acp;
    private final AssistantContexts contexts;

    @PostMapping(value = WorkerAssistantConversationRequest.PREVIEW, consumes = MediaType.APPLICATION_JSON_VALUE)
    AssistantContexts.Preview preview(@RequestBody WorkerAssistantConversationRequest request,
                                      @AuthenticationPrincipal User user) {
        requireActor(user);
        ownership.requirePreviewOwner(request.context(), user, request.identity());
        return contexts.preview(request.context(), user);
    }

    @PostMapping(value = PATH + "chat", consumes = MediaType.APPLICATION_JSON_VALUE)
    AssistantTurns.Reply chat(@PathVariable UUID id, @RequestBody WorkerAssistantConversationRequest request,
            @AuthenticationPrincipal User user) {
        requireActor(user);
        AssistantTurnInput.validateTurnInput(request.context());
        ownership.requireLocal(id, user, request.identity(), request.context());
        return turns.chat(id, request.context(), request.idempotencyKey(), user);
    }

    @PostMapping(value = PATH + "stream", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_NDJSON_VALUE)
    ResponseEntity<StreamingResponseBody> stream(@PathVariable UUID id,
            @RequestBody WorkerAssistantConversationRequest request, @AuthenticationPrincipal User user) {
        requireActor(user);
        AssistantTurnInput.validateTurnInput(request.context());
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

    private static void requireActor(User user) {
        if (user == null) {
            throw new AccessDeniedException("A user credential is required for worker I/O");
        }
    }
}
