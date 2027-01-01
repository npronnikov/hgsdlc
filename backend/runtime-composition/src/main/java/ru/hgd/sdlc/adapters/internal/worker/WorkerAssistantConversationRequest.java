package ru.hgd.sdlc.adapters.internal.worker;

import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationAccess.OwnerIdentity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

record WorkerAssistantConversationRequest(String workerId, UUID incarnationId, ChatContext context,
                                          String idempotencyKey) {
    static final String PREVIEW = "/internal/worker/assistant/preview";
    static final String PATH = "/internal/worker/assistant/conversations/{id}/";

    OwnerIdentity identity() {
        if (workerId == null || workerId.isBlank() || workerId.length() > 160 || incarnationId == null) {
            throw new ValidationException("Worker identity is required");
        }
        return new OwnerIdentity(workerId, incarnationId);
    }
}
