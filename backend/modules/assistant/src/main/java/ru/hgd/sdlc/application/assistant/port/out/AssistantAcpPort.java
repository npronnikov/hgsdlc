package ru.hgd.sdlc.application.assistant.port.out;

import ru.hgd.sdlc.application.assistant.model.AssistantChatModels;
import ru.hgd.sdlc.application.assistant.model.TurnContext;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;

public interface AssistantAcpPort {
    @FunctionalInterface
    interface Turn extends AutoCloseable {
        @Override
        void close();
    }

    /** Opens the lifetime of one request, including preparation before its prompt. */
    Turn openTurn(String sessionKey);

    String ask(String sessionKey, String message, String model);

    String askStreaming(String sessionKey, String message, String model, AcpTurnListener listener);

    // Models of the live agent session; empty until the session spawns on the first turn.
    AssistantChatModels chatModels(String sessionKey);

    // Shared per-agent model catalog (the same cached/probed source as the settings page):
    // serves the selector at chat open, before any conversation session exists. Total: probe
    // failures degrade to empty, never throw.
    AssistantChatModels chatModelCatalog();

    void cancel(String sessionKey);

    void evict(String sessionKey);

    // Atomically resolve-or-create; freshlyCreated is the single cold-session signal.
    // Admin-only skill materialization is NOT here: it rides refreshAdminArtifacts under canViewAppLogs.
    TurnContext acquire(String sessionKey);

    // Caller MUST pair a true result with releaseUserTurn in a finally.
    boolean tryAcquireUserTurn(String userId);

    void releaseUserTurn(String userId);

    // Свежий срез лога приложения в воркспейс сессии; тихий no-op без живой сессии.
    void refreshAdminArtifacts(String sessionKey);

    /** Replaces the previous turn's sanitized benchmark snapshot; empty files clear it. */
    void replaceBenchmarkArtifacts(String sessionKey, java.util.Map<String, String> files);
}
