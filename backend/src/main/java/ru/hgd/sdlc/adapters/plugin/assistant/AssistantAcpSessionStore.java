package ru.hgd.sdlc.adapters.plugin.assistant;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpClientSideConnection;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.application.assistant.model.TurnContext;
import ru.hgd.sdlc.application.assistant.port.out.SkillMaterializerPort;
import ru.hgd.sdlc.application.assistant.service.AssistantLimits;
import ru.hgd.sdlc.application.assistant.service.ContextDedup;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.settings.AgentTemplateLoader;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

@Slf4j
@Component
public class AssistantAcpSessionStore {

    static final String ASSISTANT_WORKSPACE_PREFIX = "hgsdlc-assistant-";

    private static final AcpTurnListener READ_ONLY_LISTENER = () -> AcpTurnPolicy.ASK_AGENT;

    private static final Set<String> SUPPORTED_AGENTS =
            Set.of("claude", "qwen", "gigacode", "codex", "opencode");

    private final AgentTemplateLoader agentTemplateLoader;
    private final ObjectMapper objectMapper;
    private final SkillMaterializerPort skillMaterializer;
    private final SettingsService settingsService;
    private final AcpProcessManager processManager;
    private final SessionFactory sessionFactory;

    private final ConcurrentHashMap<String, Session> sessions = new ConcurrentHashMap<>();

    // Keyed by sessionKey: a cold dedupFor() before the session exists must record into the same state the Session later adopts.
    private final ConcurrentHashMap<String, SessionDedupState> dedupStates = new ConcurrentHashMap<>();

    // Bounds concurrent assistant turns per user.
    private final ConcurrentHashMap<String, AtomicInteger> userTurnCounters = new ConcurrentHashMap<>();

    @Autowired
    public AssistantAcpSessionStore(
            AgentTemplateLoader agentTemplateLoader,
            ObjectMapper objectMapper,
            SkillMaterializerPort skillMaterializer,
            SettingsService settingsService,
            AcpProcessManager processManager
    ) {
        this(agentTemplateLoader, objectMapper, skillMaterializer, settingsService, processManager, null);
    }

    AssistantAcpSessionStore(
            AgentTemplateLoader agentTemplateLoader,
            ObjectMapper objectMapper,
            SkillMaterializerPort skillMaterializer,
            SettingsService settingsService,
            AcpProcessManager processManager,
            SessionFactory sessionFactory
    ) {
        this.agentTemplateLoader = agentTemplateLoader;
        this.objectMapper = objectMapper;
        this.skillMaterializer = skillMaterializer;
        this.settingsService = settingsService;
        this.processManager = processManager;
        this.sessionFactory = sessionFactory != null ? sessionFactory : this::createSession;
    }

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

    public String askStreaming(String sessionKey, String message, AcpTurnListener listener) {
        Session s = getOrCreate(sessionKey);
        // touch() at the START of the turn: an active session must not look stale
        // to eviction/the sweeper while a long generation is in flight.
        touch(s);
        try {
            String stopReason = s.getConnection()
                    .prompt(s.getSessionId(), message, AcpTurnPolicy.ASK_AGENT, listener, limits().turnTimeout())
                    .stopReason();
            return stopReason;
        } catch (AcpRuntimeException ex) {
            log.warn("assistant turn failed [{}]: {}", ex.getMessage(), ex.toString());
            throw ex;
        } catch (Exception ex) {
            log.error("assistant turn failed: {}", ex.getMessage(), ex);
            throw new AcpRuntimeException("ACP_ASSISTANT_FAILED", "Assistant turn failed: " + ex.getMessage());
        }
    }

    public void cancel(String sessionKey) {
        Session s = sessions.get(sessionKey);
        if (s != null) {
            s.getConnection().abortActiveTurn("client disconnected");
        }
    }

    public void resetDedup(String sessionKey) {
        // Clear in place: warm sessions cache this same state reference, so replacing the entry would desync them.
        dedupStateFor(sessionKey).clear();
    }

    public ContextDedup dedupFor(String sessionKey) {
        return new SessionDedup(dedupStateFor(sessionKey), limits().stalenessMarginChars(), limits().stalenessLargeBlockFloor());
    }

    // Use freshlyCreated from THIS call — deriving warmth separately opens an evict-between-probe-and-resolve TOCTOU.
    public TurnContext acquire(String sessionKey) {
        Entry resolved = getOrCreateEntry(sessionKey);
        ContextDedup dedup = new SessionDedup(
                resolved.session().getDedup(),
                limits().stalenessMarginChars(),
                limits().stalenessLargeBlockFloor()
        );
        return new TurnContext(dedup, resolved.freshlyCreated());
    }

    public void evict(String sessionKey) {
        Session removed;
        synchronized (this) {
            removed = sessions.remove(sessionKey);
            dedupStates.remove(sessionKey);
        }
        if (removed != null) {
            closeQuiet(removed);
        }
    }

    private Session getOrCreate(String key) {
        return getOrCreateEntry(key).session();
    }

    private Entry getOrCreateEntry(String key) {
        // Fast path: a live session is reused lock-free (the common warm case).
        Session existing = sessions.get(key);
        if (existing != null && existing.getConnection().isAlive()) {
            touch(existing);
            return new Entry(existing, false);
        }
        return createOrGetSlow(key);
    }

    // Fully serialized: spawn + cap-check + eviction under one lock avoid double-spawn and over-eviction races (JMM forbids mutating the map inside its own compute).
    private synchronized Entry createOrGetSlow(String key) {
        Session existing = sessions.get(key);
        if (existing != null && existing.getConnection().isAlive()) {
            touch(existing);
            return new Entry(existing, false);
        }
        if (existing != null) {
            // Clear dedup in place BEFORE closeQuiet: the new wrap() adopts this same state via
            // dedupStateFor(key).computeIfAbsent and would otherwise re-adopt the STALE offsets.
            // Uncleared, a cold respawn (includeHistory=true) sees every page_data block as
            // seen()->skipped, and skipped blocks never record(), so page_data is silently absent
            // for the rest of the conversation.
            dedupStateFor(key).clear();
            closeQuiet(existing);
        }
        int max = limits().maxSessions();
        if (countLiveSessionsExcluding(key) >= max) {
            if (!evictOldestIdle(key)) {
                // Every session is mid-turn: refuse rather than kill an in-flight stream.
                throw new AcpRuntimeException(
                        "ACP_ASSISTANT_BUSY",
                        "All assistant sessions are busy",
                        java.util.Map.of(
                                "max_sessions", max,
                                "retry_after_seconds", Math.max(1, limits().turnTimeout().toSeconds())
                        )
                );
            }
        }
        // Spawn honors the combined run+assistant acp_max_live_processes, not just assistant_max_sessions.
        int maxLive = settingsService.getAcpMaxLiveProcesses();
        while (processManager.liveCount() >= maxLive) {
            if (!evictOldestIdle(key)) {
                throw new AcpRuntimeException(
                        "ACP_ASSISTANT_BUSY",
                        "ACP live process capacity reached",
                        java.util.Map.of(
                                "max_live_processes", maxLive,
                                "live_processes", processManager.liveCount(),
                                "retry_after_seconds", Math.max(1, limits().turnTimeout().toSeconds())
                        )
                );
            }
        }
        Session created;
        try {
            created = wrap(sessionFactory.create(key), key);
        } catch (Exception ex) {
            throw ex instanceof AcpRuntimeException acp
                    ? acp
                    : new AcpRuntimeException("ACP_ASSISTANT_FAILED", "Assistant session failed: " + ex.getMessage());
        }
        // Increment before publishing: shutdown() iterates sessions unsynchronized and would otherwise close+decrement an unaccounted session (+1 leak).
        processManager.incrementAssistantLiveCount();
        sessions.put(key, created);
        log.info("assistant_session_spawned conversation={} workspace={}", key, created.getWorkspace());
        return new Entry(created, true);
    }

    private SessionDedupState dedupStateFor(String key) {
        return dedupStates.computeIfAbsent(key, k -> new SessionDedupState());
    }

    private Session wrap(RawSession raw, String key) {
        return new Session(
                raw.connection(),
                raw.sessionId(),
                raw.workspace(),
                raw.process(),
                System.currentTimeMillis(),
                dedupStateFor(key)
        );
    }

    private RawSession createSession(String key) {
        try {
            String codingAgent = TextUtil.trimToNull(settingsService.getRuntimeCodingAgent());
            String agent = codingAgent == null
                    ? "claude"
                    : SUPPORTED_AGENTS.contains(codingAgent) ? codingAgent : "qwen";
            String command = agentTemplateLoader.defaultAgentLaunchCommand(agent);
            Path workspace = Files.createTempDirectory(ASSISTANT_WORKSPACE_PREFIX);
            try {
                skillMaterializer.materializeInto(workspace.resolve("." + agent).resolve("skills"));
            } catch (RuntimeException ex) {
                log.debug("assistant page-skill materialize failed: {}", ex.toString());
            }
            Process process = new ProcessBuilder("bash", "-lc", command)
                    .directory(workspace.toFile())
                    .start();
            AcpClientSideConnection connection = new AcpClientSideConnection(process, workspace, objectMapper);
            connection.initialize();
            String sessionId = connection.newSession(workspace).sessionId();
            return new RawSession(connection, sessionId, workspace, process);
        } catch (Exception ex) {
            log.error("assistant session create failed: {}", ex.getMessage(), ex);
            throw new AcpRuntimeException("ACP_ASSISTANT_FAILED", "Assistant session failed: " + ex.getMessage());
        }
    }

    private int countLiveSessionsExcluding(String key) {
        int count = 0;
        for (var entry : sessions.entrySet()) {
            if (entry.getKey().equals(key)) {
                continue;
            }
            if (entry.getValue().getConnection().isAlive()) {
                count++;
            }
        }
        return count;
    }

    // Turn-aware LRU: evicts oldest idle session; returns false (-> ACP_ASSISTANT_BUSY) when all are mid-turn. Caller holds the monitor.
    private boolean evictOldestIdle(String keyToExclude) {
        Session oldest = null;
        String oldestKey = null;
        for (var entry : sessions.entrySet()) {
            if (entry.getKey().equals(keyToExclude)) {
                continue;
            }
            Session s = entry.getValue();
            if (!s.getConnection().isAlive() || s.getConnection().hasActiveTurn()) {
                continue;
            }
            if (oldest == null || s.getLastUsedMillis() < oldest.getLastUsedMillis()) {
                oldest = s;
                oldestKey = entry.getKey();
            }
        }
        if (oldestKey == null) {
            return false;
        }
        dedupStates.remove(oldestKey);
        sessions.remove(oldestKey);
        closeQuiet(oldest);
        return true;
    }

    private void touch(Session s) {
        s.setLastUsedMillis(System.currentTimeMillis());
    }

    // package-visible test support: pin a session's lastUsedMillis so eviction
    // order is deterministic in regression tests (no real-time sleeps).
    void pinLastUsedMillisForTest(String key, long millis) {
        Session s = sessions.get(key);
        if (s != null) {
            s.setLastUsedMillis(millis);
        }
    }

    boolean hasSessionForTest(String key) {
        return sessions.containsKey(key);
    }

    // Caller MUST pair a true result with releaseUserTurn.
    public boolean tryAcquireUserTurn(String userId) {
        if (userId == null || userId.isBlank()) {
            return true;
        }
        int max = limits().maxConcurrentTurnsPerUser();
        AtomicInteger counter = userTurnCounters.computeIfAbsent(userId, k -> new AtomicInteger());
        while (true) {
            int current = counter.get();
            if (current >= max) {
                return false;
            }
            if (counter.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    public void releaseUserTurn(String userId) {
        if (userId == null || userId.isBlank()) {
            return;
        }
        // computeIfPresent drops the entry at 0; a concurrent acquire after removal gets a fresh counter, so no permit is lost.
        userTurnCounters.computeIfPresent(userId, (k, counter) -> {
            int next = Math.max(0, counter.get() - 1);
            counter.set(next);
            return next == 0 ? null : counter;
        });
    }

    @PostConstruct
    void cleanupOrphanWorkspaces() {
        Path tmp = Path.of(System.getProperty("java.io.tmpdir"));
        if (!Files.isDirectory(tmp)) {
            return;
        }
        try (var dirs = Files.newDirectoryStream(tmp, ASSISTANT_WORKSPACE_PREFIX + "*")) {
            for (Path dir : dirs) {
                if (Files.isDirectory(dir)) {
                    deleteQuiet(dir);
                }
            }
        } catch (IOException ex) {
            log.debug("assistant orphan workspace cleanup failed: {}", ex.getMessage());
        }
    }

    // Turn-aware LRU: evicts idle sessions older than turnTimeout and dead connections; never mid-turn (a later turn cold-starts and re-feeds history).
    @Scheduled(fixedDelay = 60_000L)
    void sweepIdleAssistantSessions() {
        long cutoff = System.currentTimeMillis() - limits().turnTimeout().toMillis();
        for (var entry : sessions.entrySet()) {
            Session s = entry.getValue();
            AcpClientSideConnection conn = s.getConnection();
            if (!conn.isAlive()) {
                evict(entry.getKey());
            } else if (!conn.hasActiveTurn() && s.getLastUsedMillis() < cutoff) {
                evict(entry.getKey());
            }
        }
    }

    @PreDestroy
    public synchronized void shutdown() {
        for (Session s : sessions.values()) {
            closeQuiet(s);
        }
        sessions.clear();
        dedupStates.clear();
        userTurnCounters.clear();
    }

    private void closeQuiet(Session s) {
        // Kill the tree BEFORE closing the connection: destroyProcessTree snapshots descendants()
        // of the LIVE bash parent (not process.destroy — bash doesn't forward SIGTERM). Closing first
        // could kill bash, emptying the tree so the agent child escapes (reparented to pid 1 with env
        // creds) and deleteQuiet then wipes files from under the live orphan. Shares only the
        // capture-before-close invariant with AcpProcessManager.destroy() (snapshot descendants()
        // while bash is alive); the kill-vs-close order is intentionally inverted here (kill first)
        // — do NOT "normalize" it to destroy()'s capture→close→kill, that reintroduces the orphan race.
        try {
            processManager.destroyProcessTree(s.getProcess());
        } catch (Exception ex) {
            log.debug("assistant process tree destroy failed: {}", ex.getMessage());
        }
        try {
            s.getConnection().close();
        } catch (Exception ignored) {
        }
        processManager.decrementAssistantLiveCount();
        deleteQuiet(s.getWorkspace());
    }

    private static void deleteQuiet(Path dir) {
        try (var paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (Exception ignored) {
                }
            });
        } catch (Exception ignored) {
        }
    }

    private AssistantLimits limits() {
        return AssistantLimits.from(settingsService);
    }

    @Getter
    @AllArgsConstructor
    static class Session {
        private final AcpClientSideConnection connection;
        private final String sessionId;
        private final Path workspace;
        private final Process process;
        private volatile long lastUsedMillis;
        private final SessionDedupState dedup;

        void setLastUsedMillis(long lastUsedMillis) {
            this.lastUsedMillis = lastUsedMillis;
        }
    }

    private record Entry(Session session, boolean freshlyCreated) {
    }

    /** Process-spawn seam: the real impl spawns bash+agent; tests inject a fake. */
    @FunctionalInterface
    interface SessionFactory {
        RawSession create(String key) throws Exception;
    }

    record RawSession(AcpClientSideConnection connection, String sessionId, Path workspace, Process process) {
    }

    static final class SessionDedupState {
        final ConcurrentHashMap<String, Long> offsets = new ConcurrentHashMap<>();
        final AtomicLong cumulative = new AtomicLong();

        void clear() {
            offsets.clear();
            cumulative.set(0L);
        }
    }

    private static final class SessionDedup implements ContextDedup {
        private final SessionDedupState state;
        private final long marginChars;
        private final int largeBlockFloor;

        SessionDedup(SessionDedupState state, long marginChars, int largeBlockFloor) {
            this.state = state;
            this.marginChars = marginChars;
            this.largeBlockFloor = largeBlockFloor;
        }

        @Override
        public boolean seen(String hash) {
            return hash != null && state.offsets.containsKey(hash);
        }

        @Override
        public void record(String hash, int bodyChars) {
            if (hash == null) {
                return;
            }
            long at = state.cumulative.addAndGet(bodyChars);
            state.offsets.put(hash, at);
        }

        @Override
        public boolean shouldSkip(String hash, int bodyChars) {
            if (hash == null) {
                return false;
            }
            Long at = state.offsets.get(hash);
            if (at == null) {
                return false;
            }
            if (bodyChars <= largeBlockFloor) {
                return true;
            }
            return (state.cumulative.get() - at) < marginChars;
        }
    }
}
