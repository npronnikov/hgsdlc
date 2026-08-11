package ru.hgd.sdlc.adapters.plugin.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpClientSideConnection;
import ru.hgd.sdlc.application.assistant.service.ContextDedup;
import ru.hgd.sdlc.application.assistant.service.PageSkillResolver;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.settings.AgentTemplateLoader;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Phase 2 — caches one ACP process+session per assistant session key (typically
 * the authenticated user id) so subsequent turns reuse the SAME session. This
 * gives multi-turn memory and avoids the ~10s cold-spawn per turn.
 *
 * <p>Maximum reuse of {@link AcpClientSideConnection} (initialized once per
 * cached process, then re-prompted on each turn). All turns stay read-only
 * ({@link AcpTurnPolicy#ASK_AGENT}).
 *
 * <p>The cache is bounded ({@link #MAX_SESSIONS}); the LRU entry is evicted
 * when the bound is hit. Dead connections are dropped lazily on next access
 * and replaced. {@link #shutdown()} closes everything on context teardown.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AssistantAcpSessionStore {

    private static final int MAX_SESSIONS = 8;
    private static final Duration TURN_TIMEOUT = Duration.ofMinutes(3);

    /** Read-only turn: the assistant may not mutate the workspace. */
    private static final AcpTurnListener READ_ONLY_LISTENER = () -> AcpTurnPolicy.ASK_AGENT;

    /**
     * Coding-agent ids that resolve to themselves in
     * {@link AgentTemplateLoader#defaultAgentLaunchCommand}; any other setting
     * falls through to {@code qwen} there, so only these (plus the blank→claude
     * default) can be the agent actually launched — and thus the only
     * {@code .<id>/skills} dirs ever read. Keep in sync with that fallthrough.
     */
    private static final Set<String> SUPPORTED_AGENTS =
            Set.of("claude", "qwen", "gigacode", "codex", "opencode");

    private final AgentTemplateLoader agentTemplateLoader;
    private final ObjectMapper objectMapper;
    private final PageSkillResolver pageSkillResolver;
    private final SettingsService settingsService;

    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();

    /**
     * Per session-key: the set of {@code <page_data>} block body-hashes already
     * injected this session-lifetime. Backs the {@link ContextDedup} views handed
     * out by {@link #dedupFor(String)} so the prompt builder can skip re-injecting
     * unchanged blocks on a warm session. Cleared for a key on {@link #evict} /
     * {@link #resetDedup} (cold rebuild) so everything re-injects.
     */
    private final ConcurrentHashMap<String, Set<String>> injectedHashes = new ConcurrentHashMap<>();

    /**
     * Ask the agent one question on the cached session for {@code sessionKey},
     * recreating the process+session if it died. Collects the full reply text
     * via a {@link AcpTurnListener} and returns it.
     *
     * @param sessionKey   cache key (typically the user id)
     * @param message      user question
     * @return assistant reply text
     */
    public String ask(String sessionKey, String message) {
        StringBuilder collected = new StringBuilder();
        AcpTurnListener collector = new AcpTurnListener() {
            @Override
            public AcpTurnPolicy turnPolicy() {
                return READ_ONLY_LISTENER.turnPolicy();
            }

            @Override
            public void onMessage(String chunk) {
                if (chunk != null) {
                    collected.append(chunk);
                }
            }
        };
        askStreaming(sessionKey, message, collector);
        return collected.toString();
    }

    /**
     * Streaming variant of {@link #ask}: runs the same single prompt path but
     * forwards incremental {@code agent_message_chunk} events to the caller's
     * {@link AcpTurnListener#onMessage(String)} (fired in real time by
     * {@link AcpClientSideConnection}), so the caller can stream chunks to the
     * client as they arrive.
     *
     * @param sessionKey   cache key (typically the user id)
     * @param message      user question
     * @param listener     caller-supplied tap; {@code onMessage} fires per chunk.
     *                     {@code turnPolicy()} is not used on the hot path
     *                     (policy is passed explicitly to {@code prompt}) but a
     *                     sane impl should return {@link AcpTurnPolicy#ASK_AGENT}.
     * @return the turn's {@code stopReason} (e.g. {@code end_turn})
     */
    public String askStreaming(String sessionKey, String message, AcpTurnListener listener) {
        Session s = getOrCreate(sessionKey);
        try {
            String stopReason = s.getConnection()
                    .prompt(s.getSessionId(), message, AcpTurnPolicy.ASK_AGENT, listener, TURN_TIMEOUT)
                    .stopReason();
            touch(s);
            return stopReason;
        } catch (AcpRuntimeException ex) {
            log.warn("assistant turn failed [{}]: {}", ex.getMessage(), ex.toString());
            throw ex;
        } catch (Exception ex) {
            log.error("assistant turn failed: {}", ex.getMessage(), ex);
            throw new AcpRuntimeException("ACP_ASSISTANT_FAILED", "Assistant turn failed: " + ex.getMessage());
        }
    }

    /**
     * Abort the active turn (if any) for the cached session — used when the
     * streaming HTTP client has disconnected mid-turn (detected by the
     * controller's heartbeat). Completes the pending {@code session/prompt}
     * future exceptionally so {@code prompt()}'s catch fires {@code session/cancel}
     * and frees the turn slot within sub-second latency even during a generation
     * pause.
     * <p>
     * Does NOT evict the session: the ACP process+session are still alive and
     * reusable; only the HTTP client is gone. LRU / {@link #getOrCreate}'s
     * {@code isAlive()} check continues to manage reuse/cleanup as today.
     *
     * @param sessionKey cache key (typically the user id)
     */
    public void cancel(String sessionKey) {
        Session s = sessions.get(sessionKey);
        if (s != null) {
            s.getConnection().abortActiveTurn("client disconnected");
        }
    }

    /**
     * Is there a live (warm) ACP session cached for {@code sessionKey}? A warm
     * session already holds the conversation thread inside its server-side
     * sessionId, so the caller can SKIP re-feeding persisted history into the
     * prompt. Cold/missing/dead session → false → the caller must rebuild
     * context from the persisted message history.
     */
    public boolean hasAliveSession(String sessionKey) {
        Session s = sessions.get(sessionKey);
        return s != null && s.getConnection().isAlive();
    }

    /**
     * Drop the per-session body-hash set for {@code sessionKey}. Call this when
     * the ACP session is cold (fresh / missing / evicted) so every block
     * re-injects on the next rebuild — nothing is treated as already-seen.
     */
    public void resetDedup(String sessionKey) {
        injectedHashes.remove(sessionKey);
    }

    /**
     * Hand out a bound {@link ContextDedup} view over the per-session
     * body-hash set for {@code sessionKey}. Backed by
     * {@link #injectedHashes} (created lazily), so {@code seen(h)}/
     * {@code record(h)} read/write the live set shared across calls on the
     * same key. The view is stable for the session-lifetime of the key.
     */
    public ContextDedup dedupFor(String sessionKey) {
        Set<String> hashes = injectedHashes.computeIfAbsent(sessionKey, k -> ConcurrentHashMap.newKeySet());
        return new SessionDedup(hashes);
    }

    /**
     * Evict (close + remove) the cached session for {@code sessionKey}, e.g.
     * when the owning conversation is deleted. Unlike {@link #cancel} this
     * tears down the ACP process+session; the next turn for the key (if any)
     * will spawn fresh and re-feed from persisted history.
     *
     * @param sessionKey cache key (typically the conversation id)
     */
    public void evict(String sessionKey) {
        Session s = sessions.remove(sessionKey);
        if (s != null) {
            closeQuiet(s);
        }
        // The cached ACP process+session is gone, so any body-hash set for this
        // key is meaningless (the next turn will rebuild context from history).
        injectedHashes.remove(sessionKey);
    }

    private Session getOrCreate(String key) {
        Session existing = sessions.get(key);
        if (existing != null && existing.getConnection().isAlive()) {
            touch(existing);
            return existing;
        }
        if (existing != null) {
            closeQuiet(existing); // dead -> drop, recreate
        }
        if (sessions.size() >= MAX_SESSIONS) {
            evictOldest();
        }
        Session created = createSession();
        Session prev = sessions.putIfAbsent(key, created); // race-safe; if lost, close the loser
        if (prev != null) {
            closeQuiet(created);
            return prev;
        }
        return created;
    }

    private Session createSession() {
        try {
            // Resolve the coding agent from system settings (runtime.coding_agent);
            // blank → claude. Only consulted at cold-spawn. The skills dir must
            // match the agent whose command defaultAgentLaunchCommand actually
            // picks, so an unsupported value falls back to qwen here too
            // (see SUPPORTED_AGENTS) — same rule, one materialized dir.
            String codingAgent = TextUtil.trimToNull(settingsService.getRuntimeCodingAgent());
            String agent = codingAgent == null
                    ? "claude"
                    : SUPPORTED_AGENTS.contains(codingAgent) ? codingAgent : "qwen";
            String command = agentTemplateLoader.defaultAgentLaunchCommand(agent);
            // Isolated temp workspace — NOT under any repo, so the agent cannot walk up
            // to a project CLAUDE.md and leak repo context into the assistant turn.
            Path workspace = Files.createTempDirectory("hgsdlc-assistant-");
            // Deliver every trusted page-skill (read-only) into the launched agent's
            // own convention dir (.<agent>/skills) — only that one is ever read.
            try {
                pageSkillResolver.materializeInto(workspace.resolve("." + agent).resolve("skills"));
            } catch (RuntimeException ex) {
                log.debug("assistant page-skill materialize failed: {}", ex.toString());
            }
            Process process = new ProcessBuilder("bash", "-lc", command)
                    .directory(workspace.toFile())
                    .start();
            AcpClientSideConnection connection = new AcpClientSideConnection(process, workspace, objectMapper);
            connection.initialize();
            String sessionId = connection.newSession(workspace).sessionId();
            return new Session(connection, sessionId, workspace, System.currentTimeMillis());
        } catch (Exception ex) {
            log.error("assistant session create failed: {}", ex.getMessage(), ex);
            throw new AcpRuntimeException("ACP_ASSISTANT_FAILED", "Assistant session failed: " + ex.getMessage());
        }
    }

    private void evictOldest() {
        Session oldest = null;
        String oldestKey = null;
        for (var entry : sessions.entrySet()) {
            if (oldest == null || entry.getValue().getLastUsedMillis() < oldest.getLastUsedMillis()) {
                oldest = entry.getValue();
                oldestKey = entry.getKey();
            }
        }
        if (oldestKey != null && sessions.remove(oldestKey, oldest)) {
            closeQuiet(oldest);
        }
    }

    private void touch(Session s) {
        s.setLastUsedMillis(System.currentTimeMillis());
    }

    @PreDestroy
    public void shutdown() {
        for (Session s : sessions.values()) {
            closeQuiet(s);
        }
        sessions.clear();
        injectedHashes.clear();
    }

    private void closeQuiet(Session s) {
        try {
            s.getConnection().close();
        } catch (Exception ignored) {
            // best-effort cleanup
        }
        deleteQuiet(s.getWorkspace());
    }

    private static void deleteQuiet(Path dir) {
        try (var paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (Exception ignored) {
                    // best-effort cleanup
                }
            });
        } catch (Exception ignored) {
            // best-effort cleanup
        }
    }

    /**
     * Cached ACP process+session. {@code lastUsedMillis} is mutable for LRU;
     * the rest is immutable per instance.
     */
    @Getter
    @AllArgsConstructor
    static class Session {
        private final AcpClientSideConnection connection;
        private final String sessionId;
        private final Path workspace;
        private volatile long lastUsedMillis;

        void setLastUsedMillis(long lastUsedMillis) {
            this.lastUsedMillis = lastUsedMillis;
        }
    }

    /**
     * Bound {@link ContextDedup} view over one session-key's hash set in
     * {@link #injectedHashes}. Shares the live set with any other view handed
     * out for the same key (and with {@link #resetDedup}).
     */
    private static final class SessionDedup implements ContextDedup {
        private final Set<String> hashes;

        SessionDedup(Set<String> hashes) {
            this.hashes = hashes;
        }

        @Override
        public boolean seen(String hash) {
            return hash != null && hashes.contains(hash);
        }

        @Override
        public void record(String hash) {
            if (hash != null) {
                hashes.add(hash);
            }
        }
    }
}
