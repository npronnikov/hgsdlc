package ru.hgd.sdlc.application.assistant.service;

import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.domain.shared.ValidationException;


public final class AssistantTurnInput {
    /** LC-4 input caps — enforced before any persist/fetch/ACP work. */
    public static final int MAX_ENTITY_IDS = 50;
    public static final int MAX_MODEL_ID_LENGTH = 200;

    private AssistantTurnInput() {}

    // Passing validation implies context != null and message non-blank — callers use fields directly.
    public static void validateTurnInput(ChatContext context) {
        String message = context == null ? null : context.message();
        if (message == null || message.isBlank()) {
            throw new ValidationException("message is required");
        }
        validateContext(context);
    }

    public static void validateContext(ChatContext context) {
        if (context == null) {
            throw new ValidationException("context is required");
        }
        if (context.entityIds() != null && context.entityIds().size() > MAX_ENTITY_IDS) {
            throw new ValidationException("entity_ids must contain at most " + MAX_ENTITY_IDS + " items");
        }
        if (context.model() != null && context.model().length() > MAX_MODEL_ID_LENGTH) {
            throw new ValidationException("model must be at most " + MAX_MODEL_ID_LENGTH + " characters");
        }
    }
}
