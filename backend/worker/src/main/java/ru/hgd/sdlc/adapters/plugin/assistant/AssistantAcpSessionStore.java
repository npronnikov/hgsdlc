package ru.hgd.sdlc.adapters.plugin.assistant;

import jakarta.annotation.PreDestroy;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationLookup;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAcpPort;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAgentSessions;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAgentSessions.State;
import ru.hgd.sdlc.application.execution.exception.AcpClientErrors;
import ru.hgd.sdlc.domain.execution.TokenUsage;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpClientSideConnection;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.application.applogs.service.AppLogTailService;
import ru.hgd.sdlc.application.assistant.model.AssistantChatModels;
import ru.hgd.sdlc.application.assistant.model.AssistantTurnDetails;
import ru.hgd.sdlc.application.assistant.model.TurnContext;
import ru.hgd.sdlc.application.assistant.port.out.SkillMaterializerPort;
import ru.hgd.sdlc.application.assistant.service.AssistantLimits;
import ru.hgd.sdlc.application.assistant.service.ContextDedup;
import ru.hgd.sdlc.application.assistant.service.PageSkillResolver;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.support.CodingAgents;
import ru.hgd.sdlc.application.assistant.port.out.AssistantSessionSettings;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

@Slf4j
@Component
@RequiredArgsConstructor
public class AssistantAcpSessionStore {

    private static final long HANDSHAKE_TIMEOUT_SECONDS = 240;
    private static final Duration SET_MODEL_TIMEOUT = Duration.ofSeconds(60);
    private static final Pattern BENCHMARK_LOG = Pattern.compile(
            "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}-(?:stdout|stderr)-(?:[0-9]+|tail)\\.txt");

    // Memory bound for one conversation's dedup offsets (wf_68069663 leak #10): record() adds an
    // entry per distinct context-block hash on EVERY turn with no expiry, so a long-lived active
    // conversation accumulated unbounded hash->offset entries. Round power of two sized for
    // "hundreds of distinct blocks per turn x a long conversation tail". Trade-off: evicting the
    // oldest hash only means that if that exact block reappears later it is re-sent once (one
    // duplicate context block) — harmless; blocks that keep reappearing are never evicted (LRU).
    static final int MAX_DEDUP_OFFSET_ENTRIES = 4096;

    private static final AcpTurnListener READ_ONLY_LISTENER = () -> AcpTurnPolicy.ASK_AGENT;

    private final AcpProcessLauncher processLauncher;
    private final SkillMaterializerPort skillMaterializer;
    private final AssistantSessionSettings settingsService;
    private final AcpProcessManager processManager;
    private final AppLogTailService appLogTailService;

    private final WorkerRegistrationSession worker;
    private final AssistantConversationLookup conversations;
    private final RunActivityRegistry activities;

    private AssistantAgentSessions agentSessions;

    @Autowired
    void setAgentSessions(AssistantAgentSessions agentSessions) {
        this.agentSessions = agentSessions;
    }

    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Map<String, SessionDedupState> dedupStates = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> userTurnCounters = new ConcurrentHashMap<>();
    private final java.util.Set<String> activeTurns = ConcurrentHashMap.newKeySet();

    public AssistantAcpPort.Turn openTurn(String sessionKey) {
        synchronized (this) {
            if (!activeTurns.add(sessionKey)) {
                throw new AcpRuntimeException("ACP_ASSISTANT_BUSY", "A turn is already active for this conversation");
            }
        }
        final RunActivityRegistry.Permit writer;
        try {
            writer = enterWorkspaceWriter(sessionKey, true);
        } catch (RuntimeException | Error failure) {
            activeTurns.remove(sessionKey);
            throw failure;
        }
        final ru.hgd.sdlc.adapters.plugin.shared.WorkerRunProcesses.Task task;
        try {
            task = processLauncher.beginTask();
        } catch (RuntimeException | Error failure) {
            writer.close();
            activeTurns.remove(sessionKey);
            throw failure;
        }
        return new AssistantAcpPort.Turn() {
            private boolean closed;

            @Override
            public void close() {
                if (closed) {
                    return;
                }
                closed = true;
                // Session and exact native scope share the same exit confirmation. Keep
                // the conversation's workspace writer until both have finished.
                try (writer; task) {
                    evict(sessionKey);
                } finally {
                    activeTurns.remove(sessionKey);
                }
            }
        };
    }

    public String ask(String sessionKey, String message, String model) {
        return prompt(sessionKey, message, model, READ_ONLY_LISTENER).text();
    }

    public String askStreaming(String sessionKey, String message, String model, AcpTurnListener listener) {
        return prompt(sessionKey, message, model, listener).stopReason();
    }

    private AcpClientSideConnection.PromptTurnResult prompt(
            String key, String message, String model, AcpTurnListener listener) {
        try (var writer = enterWorkspaceWriter(key)) {
            Session session = getOrCreate(key);
            Origin origin = session.getOrigin();
            applyModel(session, model == null ? origin.model() : model);
            var timeout = limits().turnTimeout();
            String id = session.getSessionId();
            if (agentSessions == null) {
                return session.getConnection().prompt(id, message, AcpTurnPolicy.ASK_AGENT, listener, timeout);
            }
            UUID conversation = UUID.fromString(key);
            var capture = new AnswerCapture(listener == null ? READ_ONLY_LISTENER : listener, availableFiles(session));
            // Do not register an empty native session if preparation has already failed.
            // A rejected revision cannot own, send, or finish the competing writer's prompt.
            if (!origin.loaded()) agentSessions.start(conversation, origin.agent(), id);
            agentSessions.beforePrompt(conversation, id, session.getCurrentModelId(), message, origin.revision());
            AcpClientSideConnection.PromptTurnResult result;
            try {
                result = session.getConnection().prompt(id, message, AcpTurnPolicy.ASK_AGENT, capture, timeout);
            } catch (RuntimeException failure) {
                finishPrompt(conversation, id, capture.partial.toString(), false, capture);
                // A transport failure after submission leaves the agent's progress unknown.
                // The normal ACP timeout message recommends retrying, which is unsafe here.
                switch (AcpClientErrors.errorCode(failure)) {
                    case "ACP_TIMEOUT", "ACP_IO_FAILED", "ACP_PROCESS_TERMINATED" -> throw checkpointFailure();
                }
                throw failure;
            }
            try {
                // Capture only after the agent has flushed and stopped. The outer Turn
                // still owns the workspace writer and the process task throughout.
                if (!sessions.remove(key, session)) throw checkpointFailure();
                dedupStates.remove(key);
                close(session, () -> checkpoint(conversation, session));
            } catch (RuntimeException failure) {
                finishPrompt(conversation, id, result.text(), false, capture);
                throw checkpointFailure();
            }
            finishPrompt(conversation, id, result.text(), true, capture);
            return result;
        }
    }

    private void checkpoint(UUID conversation, Session session) {
        var checkpoint = new AssistantSessionCheckpoint(session.getWorkspace(), session.getOrigin().agent(),
                session.getSessionId());
        var connection = session.getConnection();
        try {
            agentSessions.checkpoint(conversation, session.getSessionId(), checkpoint.capture(
                    connection.agentName(), connection.agentVersion(), session.getDedup()));
        } catch (IOException failure) {
            throw checkpointFailure();
        }
    }

    private void finishPrompt(UUID conversation, String sessionId, String answer, boolean success, AnswerCapture capture) {
        try {
            agentSessions.finishPrompt(conversation, sessionId, answer, success, capture.details());
        } catch (RuntimeException failure) {
            // The final transaction may have committed. Never repeat it or resubmit the question.
            throw checkpointFailure();
        }
    }

    private static AcpRuntimeException checkpointFailure() {
        String code = "ACP_ASSISTANT_CHECKPOINT_FAILED";
        return new AcpRuntimeException(code, AcpClientErrors.safeMessageForCode(code));
    }

    private static AcpRuntimeException unavailable() {
        String code = "ACP_ASSISTANT_SESSION_UNAVAILABLE";
        return new AcpRuntimeException(code, AcpClientErrors.safeMessageForCode(code));
    }

    // On success the connection already returns the complete text. Keep a partial
    // response for interrupted streams without replaying any chunks to the caller.
    @RequiredArgsConstructor
    private static final class AnswerCapture implements AcpTurnListener {
        private static final Set<String> KINDS = Set.of("read", "edit", "delete", "move", "search", "execute",
                "think", "fetch", "switch_mode", "other");
        private static final Set<String> STATUSES = Set.of("pending", "in_progress", "completed", "failed");
        private final AcpTurnListener delegate;
        private final List<String> files;
        private final StringBuffer partial = new StringBuffer();
        private final Map<String, Tool> tools = new LinkedHashMap<>();
        private Long inputTokens;
        private Long outputTokens;

        private record Tool(String kind, String status) {}

        @Override public AcpTurnPolicy turnPolicy() { return delegate.turnPolicy(); }
        @Override public void onMessage(String chunk) {
            if (chunk != null) partial.append(chunk);
            delegate.onMessage(chunk);
        }
        @Override public void onThought(String chunk) { delegate.onThought(chunk); }
        @Override public void onUsage(TokenUsage usage, String source) {
            // ACP may repeat the same turn usage in a notification and the final reply.
            if (usage != null && usage.known() && !Boolean.TRUE.equals(usage.details().get("cumulative"))
                    && usage.inputTokens() >= 0 && usage.outputTokens() >= 0) {
                synchronized (this) {
                    inputTokens = usage.inputTokens();
                    outputTokens = usage.outputTokens();
                }
            }
            delegate.onUsage(usage, source);
        }
        @Override public void onToolCall(String id, String title, String kind, String status) {
            recordTool(id, kind, status);
            delegate.onToolCall(id, title, kind, status);
        }
        @Override public void onToolCallUpdate(String id, String status) {
            recordTool(id, null, status);
            delegate.onToolCallUpdate(id, status);
        }

        private synchronized void recordTool(String id, String kind, String status) {
            if (id == null || id.isBlank()) return;
            Tool previous = tools.getOrDefault(id, new Tool("other", "unknown"));
            tools.put(id, new Tool(kind != null && KINDS.contains(kind) ? kind : previous.kind(),
                    status != null && STATUSES.contains(status) ? status : previous.status()));
        }

        synchronized AssistantTurnDetails details() {
            return new AssistantTurnDetails(files,
                    tools.values().stream().map(t -> t.kind() + ":" + t.status()).toList(), inputTokens, outputTokens);
        }
    }

    public void cancel(String sessionKey) {
        Session s = sessions.get(sessionKey);
        if (s != null) {
            s.getConnection().abortActiveTurn("client disconnected");
        }
    }

    /** Remember the selection across process restarts without loading a checkpoint or starting an agent. */
    public AssistantChatModels chatModels(String sessionKey) {
        Session s = sessionKey == null ? null : sessions.get(sessionKey);
        if (s == null || !s.getConnection().isAlive()) {
            if (sessionKey != null && agentSessions != null) {
                return new AssistantChatModels(List.of(),
                        agentSessions.selectedModel(UUID.fromString(sessionKey)).orElse(null));
            }
            return AssistantChatModels.empty();
        }
        return new AssistantChatModels(
                s.getAvailableModels().stream()
                        .map(m -> new AssistantChatModels.Model(m.modelId(), m.name(), m.description()))
                        .toList(),
                s.getCurrentModelId());
    }

    /**
     * Админ-артефакты в воркспейс живой сессии: свежий срез лога приложения и
     * закрытые скиллы (гейт canViewAppLogs — на контроллере; поэтому же они не
     * материализуются при создании сессии — респавн из ask-пути не знает прав
     * пользователя). Нет сессии, соединение мертво или ошибка записи — тихий
     * no-op: артефакты вспомогательные и не должны ронять user-turn.
     */
    public void refreshAdminArtifacts(String sessionKey) {
        try (var writer = enterWorkspaceWriter(sessionKey)) {
            writeAdminArtifacts(sessionKey);
        }
    }

    private void writeAdminArtifacts(String sessionKey) {
        Session s = sessionKey == null ? null : sessions.get(sessionKey);
        if (s == null || !s.getConnection().isAlive()) {
            log.debug("assistant admin artifacts refresh skipped: no live session for {}", sessionKey);
            return;
        }
        try {
            appLogTailService.writeWorkspaceSnapshot(s.getWorkspace());
            s.getOrigin().providedFiles().add("logs/app.log");
            String agent = s.getOrigin().agent() == null ? agentName() : s.getOrigin().agent();
            skillMaterializer.materializeAdminSkillsInto(skillsDir(s.getWorkspace(), agent));
            for (String stem : PageSkillResolver.ADMIN_ONLY_STEMS) {
                s.getOrigin().providedFiles().add(skillFile(agent, stem));
            }
        } catch (RuntimeException ex) {
            log.debug("assistant admin artifacts refresh failed: {}", ex.toString());
        }
    }

    public void replaceBenchmarkArtifacts(String sessionKey, Map<String, String> files) {
        try (var writer = enterWorkspaceWriter(sessionKey)) {
            writeBenchmarkArtifacts(sessionKey, files);
        }
    }

    private void writeBenchmarkArtifacts(String sessionKey, Map<String, String> files) {
        Session session = sessions.get(sessionKey);
        if (session == null || !session.getConnection().isAlive()) return;
        Path root = session.getWorkspace().resolve("benchmark-context");
        session.getOrigin().providedFiles().removeIf(file -> file.startsWith("benchmark-context/"));
        try {
            // Files.walk does not follow symbolic links. Never write through an agent-created link.
            if (Files.exists(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                try (var paths = Files.walk(root)) {
                    for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
                }
            }
            if (files.isEmpty()) return;
            Files.createDirectory(root);
            for (var file : files.entrySet()) {
                if (!file.getKey().matches("[a-zA-Z0-9._-]+")) throw new IllegalArgumentException("Invalid artifact name");
                Files.writeString(root.resolve(file.getKey()), file.getValue(),
                        java.nio.charset.StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.CREATE_NEW);
                if ("index.json".equals(file.getKey()) || BENCHMARK_LOG.matcher(file.getKey()).matches()) {
                    session.getOrigin().providedFiles().add("benchmark-context/" + file.getKey());
                }
            }
        } catch (IOException ex) {
            // Fail the turn rather than expose a stale snapshot after a failed replacement.
            throw new IllegalStateException("Cannot refresh benchmark assistant artifacts", ex);
        }
    }

    private static Path skillsDir(Path workspace, String agent) {
        return workspace.resolve("." + agent).resolve("skills");
    }

    private static String skillFile(String agent, String stem) {
        return "." + agent + "/skills/" + stem + "/SKILL.md";
    }

    // Enumerate only the platform's skills before launching the agent. Its workspace
    // later contains private runtime files and may contain arbitrary agent-chosen names.
    private static Set<String> publishedSkills(Path skills, String agent) {
        Set<String> files = ConcurrentHashMap.newKeySet();
        if (!Files.isDirectory(skills)) return files;
        try (var paths = Files.list(skills)) {
            paths.map(path -> path.getFileName().toString())
                    .filter(stem -> stem.matches("[a-z0-9][a-z0-9_-]*") && !PageSkillResolver.ADMIN_ONLY_STEMS.contains(stem))
                    .forEach(stem -> files.add(skillFile(agent, stem)));
        } catch (IOException | java.io.UncheckedIOException ignored) {
            // Metadata is optional when the materializer cannot publish all of its skills.
        }
        return files;
    }

    private static List<String> availableFiles(Session session) {
        return session.getOrigin().providedFiles().stream().filter(name -> {
            Path file = session.getWorkspace().resolve(name);
            try {
                return Files.isRegularFile(file) && Files.isReadable(file) && file.equals(file.toRealPath());
            } catch (IOException ignored) {
                return false;
            }
        }).sorted().toList();
    }

    private String agentName() {
        String codingAgent = TextUtil.trimToNull(settingsService.getRuntimeCodingAgent());
        return codingAgent == null
                ? "claude"
                : CodingAgents.isSupported(codingAgent) ? codingAgent : "qwen";
    }

    // Gate-path semantics (AcpRuntimeAdapter.selectModel): apply only a KNOWN model — an
    // empty list means the agent did not report models, so trust the request. A failed or
    // unknown set_model never fails the turn: the agent keeps its current model.
    private void applyModel(Session s, String model) {
        if (model == null || model.equals(s.getCurrentModelId())) {
            return;
        }
        List<AcpClientSideConnection.ModelInfo> available = s.getAvailableModels();
        if (!available.isEmpty() && available.stream().noneMatch(m -> model.equals(m.modelId()))) {
            log.debug("assistant model [{}] not reported by session; keeping current model", model);
            return;
        }
        try {
            s.getConnection().setModel(s.getSessionId(), model, SET_MODEL_TIMEOUT);
            s.setCurrentModelId(model);
        } catch (Exception ex) {
            log.warn("assistant set_model failed; keeping current model: {}", ex.toString());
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
        try (var writer = enterWorkspaceWriter(sessionKey)) {
            Entry resolved = getOrCreateEntry(sessionKey);
            ContextDedup dedup = new SessionDedup(
                    resolved.session().getDedup(),
                    limits().stalenessMarginChars(),
                    limits().stalenessLargeBlockFloor()
            );
            return new TurnContext(dedup, resolved.freshlyCreated());
        }
    }

    private RunActivityRegistry.Permit enterWorkspaceWriter(String sessionKey) {
        return enterWorkspaceWriter(sessionKey, false);
    }

    private RunActivityRegistry.Permit enterWorkspaceWriter(String sessionKey, boolean exclusive) {
        UUID conversationId = UUID.fromString(sessionKey);
        UUID activityId = conversationActivityId(conversationId);
        var writer = exclusive ? activities.enterWhenIdle(activityId) : activities.enterWriter(activityId);
        try {
            if (conversations.findById(conversationId).isEmpty()) {
                throw new NotFoundException("Assistant conversation no longer exists");
            }
            return writer;
        } catch (RuntimeException | Error failure) {
            writer.close();
            throw failure;
        }
    }

    public synchronized void evict(String sessionKey) {
        Session removed = sessions.remove(sessionKey);
        dedupStates.remove(sessionKey);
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
            if (activeTurns.contains(key)) {
                throw new AcpRuntimeException("ACP_ASSISTANT_FAILED", "Assistant process exited during the active turn");
            }
            dedupStateFor(key).clear();
            closeQuiet(existing);
        }
        int max = limits().maxSessions();
        if (max == 0) throw new AcpRuntimeException("ACP_ASSISTANT_BUSY", "Assistant sessions are disabled");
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
        UUID slot = UUID.randomUUID();
        try {
            processManager.acquireAssistantSlot(slot);
        } catch (ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException ex) {
            if (!evictOldestIdle(key)) throw new AcpRuntimeException("ACP_ASSISTANT_BUSY", "ACP live process capacity reached");
            try {
                processManager.acquireAssistantSlot(slot);
            } catch (ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException retry) {
                throw new AcpRuntimeException("ACP_ASSISTANT_BUSY", "ACP live process capacity reached");
            }
        }
        Session created;
        try {
            created = wrap(createSession(key), key);
            created.setCapacityOwner(slot);
        } catch (Exception ex) {
            if (ex instanceof PendingAssistantCleanup pending) {
                processLauncher.deferCleanup(pending.started, () -> finishCleanup(slot, pending.workspace));
            } else {
                processManager.releaseAssistantSlot(slot);
            }
            throw ex instanceof AcpRuntimeException acp
                    ? acp
                    : new AcpRuntimeException("ACP_ASSISTANT_FAILED", "Assistant session failed: " + ex.getMessage());
        }
        sessions.put(key, created);
        log.info("assistant_session_spawned conversation={} workspace={}", key, created.getWorkspace());
        return new Entry(created, !created.getOrigin().loaded());
    }

    private SessionDedupState dedupStateFor(String key) {
        return dedupStates.computeIfAbsent(key, k -> new SessionDedupState());
    }

    private Session wrap(RawSession raw, String key) {
        AcpClientSideConnection.SessionModelState models = raw.models();
        return new Session(
                raw.connection(),
                raw.origin(),
                raw.sessionId(),
                raw.workspace(),
                raw.process(),
                System.currentTimeMillis(),
                dedupStateFor(key),
                models == null || models.availableModels() == null ? List.of() : models.availableModels(),
                models == null ? null : models.currentModelId()
        );
    }

    // Spawn seam: tests override this instead of spawning a real agent process.
    RawSession createSession(String key) throws Exception {
        AcpProcessLauncher.StartedAcpProcess started = null;
        Process process = null;
        AcpClientSideConnection connection = null;
        Path workspace = null;
        String agent = agentName();
        State previous = agentSessions == null ? null : agentSessions.find(UUID.fromString(key)).orElse(null);
        if (previous != null && !agent.equals(previous.agent())) throw unavailable();
        try {
            workspace = createWorkspace(key);
            var dedup = dedupStateFor(key);
            dedup.clear();
            String bridge = previous == null ? "" : new AssistantSessionCheckpoint(workspace, agent, previous.sessionId())
                    .restore(previous.state(), dedup);
            Path skills = skillsDir(workspace, agent);
            try {
                // закрытые скиллы сюда не входят: они приезжают per-turn через
                // refreshAdminArtifacts под гейтом canViewAppLogs
                skillMaterializer.materializeInto(skills);
            } catch (RuntimeException ex) {
                log.debug("assistant page-skill materialize failed: {}", ex.toString());
            }
            Set<String> providedFiles = publishedSkills(skills, agent);
            // A mute-but-alive agent (npx stuck downloading, waiting on login) must fail into the
            // cleanup path instead of blocking the store monitor forever. Capped below turnTimeout:
            // a second full turn budget would push spawn+prompt past the async request-timeout.
            Duration handshakeTimeout = Duration.ofSeconds(
                    Math.min(limits().turnTimeout().toSeconds(), HANDSHAKE_TIMEOUT_SECONDS));
            UUID contextId = conversationActivityId(UUID.fromString(key));
            started = processLauncher.startAssistant(agent, workspace, contextId, handshakeTimeout);
            process = started.process();
            connection = started.connection();
            if (previous != null && (!connection.supportsSessionLoad()
                    || !bridge.isEmpty() && !bridge.equals(connection.agentName()))) {
                throw unavailable();
            }
            var resolved = previous == null ? connection.newSession(workspace, handshakeTimeout)
                    : connection.loadSession(workspace, previous.sessionId(), handshakeTimeout);
            if (resolved.sessionId() == null || resolved.sessionId().isBlank()
                    || previous != null && !previous.sessionId().equals(resolved.sessionId())) {
                throw unavailable();
            }
            var origin = new Origin(agent, previous != null, previous == null ? null : previous.model(),
                    previous == null ? 0 : previous.revision(), providedFiles);
            return new RawSession(connection, resolved.sessionId(), resolved.models(), workspace, process, origin);
        } catch (Exception ex) {
            dedupStates.remove(key);
            if (ex instanceof AcpProcessLauncher.ManagedStopUnconfirmed pending) {
                throw new PendingAssistantCleanup(pending, workspace);
            }
            if (started != null && processLauncher.hasManagedGroup(process)) {
                try {
                    processLauncher.stop(started);
                } catch (AcpProcessLauncher.ManagedStopUnconfirmed pending) {
                    throw new PendingAssistantCleanup(pending, workspace);
                }
            } else {
                closeUnmanaged(process, connection);
            }
            if (workspace != null) {
                deleteQuiet(workspace);
            }
            log.warn("assistant session initialization failed agent={} loading={} cause={}",
                    agent, previous != null, ex.getClass().getSimpleName());
            if (previous != null) throw unavailable();
            throw new AcpRuntimeException("ACP_ASSISTANT_FAILED", "Assistant session failed");
        }
    }

    /** Distinguishes an assistant writer from a Run even if their resource IDs coincide. */
    public static UUID conversationActivityId(UUID conversation) {
        return UUID.nameUUIDFromBytes(("hgsdlc/assistant/" + conversation).getBytes(StandardCharsets.UTF_8));
    }

    private Path createWorkspace(String key) throws IOException {
        if (!worker.acceptsWork()) {
            throw new IOException("An active worker workspace is required for the assistant");
        }
        Path root = Path.of(worker.workspaceRoot()).toRealPath();
        Path conversations = checkedDirectory(root.resolve("assistant"));
        Path conversation = checkedDirectory(conversations.resolve(UUID.fromString(key).toString()));
        // Preserve the per-chat cwd across processes. Never enter a leftover directory.
        Path workspace = conversation.resolve("session");
        if (workspace.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            return Files.createDirectory(workspace,
                    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        }
        return Files.createDirectory(workspace);
    }

    private static Path checkedDirectory(Path path) throws IOException {
        Files.createDirectories(path);
        if (!path.equals(path.toRealPath())) {
            throw new IOException("Assistant workspace path resolves outside its expected location");
        }
        return path;
    }

    private int countLiveSessionsExcluding(String key) {
        int count = 0;
        for (var entry : sessions.entrySet()) {
            if (entry.getKey().equals(key)) {
                continue;
            }
            if (entry.getValue().getConnection().isAlive() || activeTurns.contains(entry.getKey())) {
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
            if (entry.getKey().equals(keyToExclude) || activeTurns.contains(entry.getKey())) {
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

    @PreDestroy
    public synchronized void shutdown() {
        for (Session s : sessions.values()) {
            closeQuiet(s);
        }
        sessions.clear();
        dedupStates.clear();
        userTurnCounters.clear();
    }

    private void closeQuiet(Session session) {
        close(session, null);
    }

    private void close(Session session, Runnable afterStop) {
        UUID slot = session.getCapacityOwner();
        Path workspace = session.getWorkspace();
        Process process = session.getProcess();
        AcpClientSideConnection connection = session.getConnection();
        if (processLauncher.hasManagedGroup(process)) {
            var started = new AcpProcessLauncher.StartedAcpProcess("", process, connection);
            try {
                processLauncher.stop(started);
            } catch (AcpProcessLauncher.ManagedStopUnconfirmed pending) {
                processLauncher.deferCleanup(pending.started(), () -> finishCleanup(slot, workspace));
                if (afterStop != null) throw checkpointFailure();
                return;
            }
        } else if (!closeUnmanaged(process, connection) && afterStop != null) {
            finishCleanup(slot, workspace);
            throw checkpointFailure();
        }
        try {
            if (afterStop != null) afterStop.run();
        } finally {
            finishCleanup(slot, workspace);
        }
    }

    private boolean closeUnmanaged(Process process, AcpClientSideConnection connection) {
        boolean stopped = true;
        if (process != null) {
            try {
                processManager.destroyProcessTree(process);
            } catch (Exception ex) {
                stopped = false;
                log.debug("assistant process tree destroy failed: {}", ex.getMessage());
            }
        }
        if (connection != null) {
            try {
                connection.close();
            } catch (Exception ignored) {
            }
        }
        return stopped && (process == null || !process.isAlive());
    }

    private void finishCleanup(UUID slot, Path workspace) {
        processManager.releaseAssistantSlot(slot);
        if (workspace != null) {
            deleteQuiet(workspace);
        }
    }

    private static final class PendingAssistantCleanup extends AcpRuntimeException {
        private final AcpProcessLauncher.StartedAcpProcess started;
        private final Path workspace;

        private PendingAssistantCleanup(AcpProcessLauncher.ManagedStopUnconfirmed failure, Path workspace) {
            super("ACP_ASSISTANT_FAILED", "Assistant process stop could not be confirmed");
            initCause(failure);
            this.started = failure.started();
            this.workspace = workspace;
        }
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
        private final java.util.concurrent.atomic.AtomicReference<UUID> capacitySlot = new java.util.concurrent.atomic.AtomicReference<>();
        UUID getCapacityOwner() { return capacitySlot.getAndSet(null); }
        void setCapacityOwner(UUID owner) { capacitySlot.set(owner); }
        private final AcpClientSideConnection connection;
        private final Origin origin;
        private final String sessionId;
        private final Path workspace;
        private final Process process;
        @Setter
        private volatile long lastUsedMillis;
        private final SessionDedupState dedup;
        private final List<AcpClientSideConnection.ModelInfo> availableModels;
        // Updated after a successful set_model so chatModels() reflects the choice.
        @Setter
        private volatile String currentModelId;
    }

    private record Entry(Session session, boolean freshlyCreated) {
    }

    record Origin(String agent, boolean loaded, String model, long revision, Set<String> providedFiles) {}

    record RawSession(
            AcpClientSideConnection connection,
            String sessionId,
            AcpClientSideConnection.SessionModelState models,
            Path workspace,
            Process process,
            Origin origin
    ) {
        RawSession(AcpClientSideConnection connection, String id, AcpClientSideConnection.SessionModelState models,
                Path workspace, Process process) {
            this(connection, id, models, workspace, process, new Origin(null, false, null, 0, ConcurrentHashMap.newKeySet()));
        }
    }

    static final class SessionDedupState {
        // LRU-capped offsets (wf_68069663 leak #10): access-ordered LinkedHashMap so record()'s
        // put and shouldSkip()'s get keep frequently reappearing blocks pinned at the tail, and
        // only blocks not touched for MAX_DEDUP_OFFSET_ENTRIES newer entries are evicted (O(1)
        // via removeEldestEntry). synchronizedMap instead of CHM because access-order maintenance
        // mutates links on get()/put(): every read/write must hold the same mutex. Turns are
        // serialized per user, but the same conversation's state can be reached from different
        // request/async-stream threads (and a GATE conversation by several users), so cross-thread
        // access is real. Nothing iterates this map (only get/put/containsKey/clear), so
        // synchronizedMap's "synchronize manually to iterate" caveat never applies.
        final Map<String, Long> offsets = Collections.synchronizedMap(
                new LinkedHashMap<>(16, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                        return size() > MAX_DEDUP_OFFSET_ENTRIES;
                    }
                });
        final AtomicLong cumulative = new AtomicLong();

        void clear() {
            offsets.clear();
            cumulative.set(0L);
        }
    }

    @RequiredArgsConstructor
    private static final class SessionDedup implements ContextDedup {
        private final SessionDedupState state;
        private final long marginChars;
        private final int largeBlockFloor;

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
