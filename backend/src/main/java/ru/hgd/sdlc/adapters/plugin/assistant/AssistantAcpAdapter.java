package ru.hgd.sdlc.adapters.plugin.assistant;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.service.ContextDedup;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;

/**
 * Thin facade between the in-UI assistant and a real coding agent over ACP.
 *
 * <p>Phase 2: process+session lifecycle moved to {@link AssistantAcpSessionStore},
 * which caches one ACP connection per session key (typically user id) so
 * subsequent turns reuse the same session — multi-turn memory, no cold-spawn
 * per turn. This class just delegates so {@code AssistantController}'s
 * dependency stays stable.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AssistantAcpAdapter {

    private final AssistantAcpSessionStore sessionStore;

    /**
     * Ask the agent one question on the cached session for {@code sessionKey}.
     *
     * @param sessionKey   cache key (typically the user id)
     * @param codingAgent  e.g. {@code "claude"}; blank/null falls back to claude
     * @param message      user question
     * @return assistant reply text
     */
    public String ask(String sessionKey, String codingAgent, String message) {
        return sessionStore.ask(sessionKey, codingAgent, message);
    }

    /**
     * Streaming variant of {@link #ask}: same cached-session prompt path, but
     * the caller's {@link AcpTurnListener} receives incremental
     * {@code agent_message_chunk} events in real time.
     *
     * @return the turn's {@code stopReason} (e.g. {@code end_turn})
     */
    public String askStreaming(String sessionKey, String codingAgent, String message, AcpTurnListener listener) {
        return sessionStore.askStreaming(sessionKey, codingAgent, message, listener);
    }

    /**
     * Abort the active turn (if any) for the cached session, e.g. when the
     * streaming HTTP client has disconnected. Frees the turn slot via the cancel
     * bridge without evicting the cached ACP process+session.
     */
    public void cancel(String sessionKey) {
        sessionStore.cancel(sessionKey);
    }

    /**
     * Close + remove the cached ACP process+session for {@code sessionKey}, e.g.
     * when the owning conversation is deleted. The next turn for the key spawns
     * fresh and re-feeds from persisted history.
     */
    public void evict(String sessionKey) {
        sessionStore.evict(sessionKey);
    }

    /**
     * True if a live (warm) ACP session is cached for {@code sessionKey}. A warm
     * session already holds the full conversation thread server-side, so the
     * caller can skip re-feeding persisted history into the prompt.
     */
    public boolean hasAliveSession(String sessionKey) {
        return sessionStore.hasAliveSession(sessionKey);
    }

    /**
     * Drop the per-session body-hash set for {@code sessionKey} (cold rebuild):
     * every {@code <page_data>} block re-injects on the next prompt build.
     */
    public void resetDedup(String sessionKey) {
        sessionStore.resetDedup(sessionKey);
    }

    /**
     * Hand out the per-session {@link ContextDedup} view bound to
     * {@code sessionKey}. The caller threads it into the prompt builder so
     * unchanged blocks are skipped on a warm session.
     */
    public ContextDedup dedupFor(String sessionKey) {
        return sessionStore.dedupFor(sessionKey);
    }
}
