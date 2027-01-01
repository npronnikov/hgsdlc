package ru.hgd.sdlc.adapters.rest.assistant;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.adapters.internal.worker.WorkerAssistantConversationClient;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.port.in.AssistantContexts;
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationAccess;
import ru.hgd.sdlc.domain.auth.User;

import java.util.Optional;
import java.util.UUID;

@RestController
@RequestMapping("/api/assistant")
public class AssistantContextController {
    private final AssistantContexts contexts;
    private final AssistantConversationAccess ownership;
    private final Optional<WorkerAssistantConversationClient> worker;

    public AssistantContextController(AssistantContexts contexts, AssistantConversationAccess ownership,
                                      Optional<WorkerAssistantConversationClient> worker) {
        this.contexts = contexts;
        this.ownership = ownership;
        this.worker = worker;
    }

    @GetMapping("/conversations/{id}/context")
    public ResponseEntity<AssistantContexts.History> context(@PathVariable UUID id, @AuthenticationPrincipal User user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(contexts.history(id, user));
    }

    @PostMapping("/context/preview")
    public ResponseEntity<AssistantContexts.Preview> preview(@RequestBody ChatContext context,
                                                              @AuthenticationPrincipal User user) {
        var preview = worker.map(client -> client.preview(ownership.previewOwner(context, user), context))
                .orElseGet(() -> contexts.preview(context, user));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(preview);
    }
}
