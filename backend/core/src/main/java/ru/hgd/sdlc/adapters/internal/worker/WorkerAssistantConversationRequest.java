package ru.hgd.sdlc.adapters.internal.worker;

import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

record WorkerAssistantConversationRequest(String workerId, UUID incarnationId, ChatContext context,
                                          String idempotencyKey) {
    static final String PATH = "/internal/worker/assistant/conversations/{id}/";

    Identity identity() {
        if (workerId == null || workerId.isBlank() || workerId.length() > 160 || incarnationId == null) {
            throw new ValidationException("Worker identity is required");
        }
        return new Identity(workerId, incarnationId);
    }
}
