package ru.hgd.sdlc.adapters.rest.assistant;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import ru.hgd.sdlc.adapters.internal.worker.WorkerAssistantConversationClient;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationAccess;
import ru.hgd.sdlc.application.assistant.port.in.AssistantTurns;
import ru.hgd.sdlc.application.assistant.service.AssistantNdjson;
import ru.hgd.sdlc.application.assistant.service.AssistantTurnInput;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.Optional;
import java.util.UUID;

@RestController
@RequestMapping("/api/assistant")
public class AssistantStreamController {
    private final Optional<AssistantConversationAccess> ownership;
    private final Optional<WorkerAssistantConversationClient> workerClient;
    private final Optional<AssistantTurns> localTurns;
    private final AssistantNdjson ndjson;

    public AssistantStreamController(Optional<AssistantConversationAccess> ownership,
            Optional<WorkerAssistantConversationClient> workerClient, Optional<AssistantTurns> localTurns,
            AssistantNdjson ndjson) {
        this.ownership = ownership;
        this.workerClient = workerClient;
        this.localTurns = localTurns;
        this.ndjson = ndjson;
    }

    @PostMapping(value = "/conversations/{id}/chat/stream", produces = MediaType.APPLICATION_NDJSON_VALUE)
    public ResponseEntity<StreamingResponseBody> chatStream(
            @PathVariable UUID id,
            @RequestBody ChatContext context,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            Authentication authentication) {
        User user = (User) authentication.getPrincipal();
        if (ownership.isEmpty()) {
            var stream = local().stream(id, context, idempotencyKey, user);
            return ndjsonBody(stream::write);
        }
        try {
            AssistantTurnInput.validateTurnInput(context);
        } catch (ValidationException ex) {
            return ndjsonBody(out -> ndjson.writeError(out, "validation_error", ex.getMessage()));
        }
        var access = ownership.get();
        var owner = access.bind(id, user, context);
        if (workerClient.isPresent()) {
            return ndjsonBody(workerClient.get().stream(owner, id, context, idempotencyKey));
        }
        access.requireLocal(id, user, owner.identity(), context);
        var stream = local().stream(id, context, idempotencyKey, user);
        return ndjsonBody(out -> {
            access.requireLocal(id, user, owner.identity(), context);
            stream.write(out);
        });
    }

    private AssistantTurns local() {
        return localTurns.orElseThrow(() ->
                new RunWorkerUnavailableException("The assigned assistant worker is unavailable"));
    }

    private static ResponseEntity<StreamingResponseBody> ndjsonBody(StreamingResponseBody body) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_NDJSON).body(body);
    }
}
