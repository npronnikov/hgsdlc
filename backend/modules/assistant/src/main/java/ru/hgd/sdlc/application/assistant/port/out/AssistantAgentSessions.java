package ru.hgd.sdlc.application.assistant.port.out;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import ru.hgd.sdlc.application.assistant.model.AssistantContextTurn;
import ru.hgd.sdlc.application.assistant.model.AssistantTurnDetails;

/** Native ACP state is never reconstructed from the human-readable transcript. */
public interface AssistantAgentSessions {
    record State(String agent, String sessionId, byte[] state, String model, long revision) {}

    Optional<State> find(UUID conversationId);
    Optional<String> selectedModel(UUID conversationId);
    void start(UUID conversationId, String agent, String sessionId);
    void beforePrompt(UUID conversationId, String sessionId, String model, String prompt, long revision);
    void checkpoint(UUID conversationId, String sessionId, byte[] state);
    default void finishPrompt(UUID conversationId, String sessionId, String answer, boolean success) {
        finishPrompt(conversationId, sessionId, answer, success, null);
    }
    void finishPrompt(UUID conversationId, String sessionId, String answer, boolean success, AssistantTurnDetails details);
    List<AssistantContextTurn> context(UUID conversationId);
}
