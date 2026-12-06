package ru.hgd.sdlc.adapters.plugin.repochat;

import jakarta.annotation.PreDestroy;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpClientSideConnection;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessManager;
import ru.hgd.sdlc.application.assistant.model.AssistantChatModels;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAcpPort;
import ru.hgd.sdlc.application.assistant.service.AssistantLimits;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.exception.AcpProcessLimitReachedException;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.support.CodingAgents;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.application.repochat.port.out.RepoChatAgentPort;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.repochat.RepoChatMode;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

/**
 * ACP-сессии чатов по репозиторию. Песочница — та же, что у AI-ноды:
 * <ul>
 *   <li>процесс стартует тем же {@link AcpProcessLauncher} с launch-командой агента рантайма;</li>
 *   <li>agent settings JSON рантайма материализуется в рабочую копию тем же
 *       {@link RunWorkspaceBootstrap#materializeAgentSettingsJson(String, Path)};</li>
 *   <li>граница файлового канала ACP — корень песочницы чата, ход «Правки» идёт с политикой
 *       {@link AcpTurnPolicy#REPO_CHAT} (выдача разрешений как у AI-ноды), «План» — с
 *       {@link AcpTurnPolicy#REPO_CHAT_PLAN} (запись запрещена, инструменты отклоняются точечно).</li>
 * </ul>
 * Каталоги песочницы принадлежат чату и при эвикции процесса не удаляются.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RepoChatAcpSessionStore implements RepoChatAgentPort {
    private static final long HANDSHAKE_TIMEOUT_SECONDS = 240;
    private static final Duration SET_MODEL_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration QUESTION_ALLOWANCE = Duration.ofMinutes(30);
    /** Идентификаторы режима агента без правок: plan (claude, qwen, opencode), read-only (codex). */
    private static final Set<String> PLAN_MODE_IDS = Set.of("plan", "read-only");

    private final AcpProcessLauncher processLauncher;
    private final AcpProcessManager processManager;
    private final SettingsService settingsService;
    private final RunWorkspaceBootstrap workspaceBootstrap;
    private final AssistantAcpPort assistantAcpPort;

    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    /** Локи запуска по чатам (страйпы): фиксированный набор, не растёт с числом чатов. */
    private final Object[] chatLocks = Stream.generate(Object::new).limit(64).toArray();
    /** Сессии, которые запускаются прямо сейчас и ещё не попали в {@link #sessions}. */
    private final AtomicInteger spawning = new AtomicInteger();

    @Override
    public String prompt(UUID chatId, Path sandboxRoot, Path repoRoot, String message, String history,
                         RepoChatMode mode, String model, AcpTurnListener listener) {
        // Подъём сессии и переключение режима/модели идут до регистрации хода в соединении, и
        // abortActiveTurn в это время ничего не прерывает: отмену проверяем на каждом шаге сами.
        requireNotCancelled(listener);
        // сессия возвращается занятой: пока идёт подготовка хода (set_mode/set_model) и сам ход,
        // эвикция по ёмкости и простою её не трогает
        Session session = getOrCreate(chatId, sandboxRoot, repoRoot);
        try {
            session.setLastUsedMillis(System.currentTimeMillis());
            requireNotCancelled(listener);
            applyMode(chatId, session, mode);
            requireNotCancelled(listener);
            applyModel(session, model);
            requireNotCancelled(listener);
            // история уходит с первым промптом, реально отправленным в эту сессию: ход, упавший
            // раньше (нет режима плана, set_mode, отмена), не должен лишить контекста следующие
            boolean withHistory = session.takeHistoryDelivery() && TextUtil.trimToNull(history) != null;
            String text = withHistory ? history + "\n\n" + message : message;
            AcpTurnPolicy policy = mode == RepoChatMode.EDIT ? AcpTurnPolicy.REPO_CHAT : AcpTurnPolicy.REPO_CHAT_PLAN;
            return session.getConnection()
                    .prompt(session.getSessionId(), text, policy, cancelAware(listener, session.getConnection()),
                            turnDeadline())
                    .stopReason();
        } catch (AcpRuntimeException ex) {
            log.warn("repo chat turn failed [{}]: {}", chatId, ex.toString());
            throw ex;
        } catch (Exception ex) {
            log.error("repo chat turn failed [{}]: {}", chatId, ex.getMessage(), ex);
            throw new AcpRuntimeException("REPO_CHAT_AGENT_FAILED", "Agent turn failed: " + ex.getMessage());
        } finally {
            session.setLastUsedMillis(System.currentTimeMillis());
            session.release();
        }
    }

    private static void requireNotCancelled(AcpTurnListener listener) {
        if (listener != null && listener.cancelRequested()) {
            throw new AcpRuntimeException("ACP_CLIENT_GONE", "cancelled by user");
        }
    }

    /**
     * Слушатель, который обрывает ход при первом событии после отмены. Закрывает окно между
     * последней проверкой отмены и регистрацией хода в соединении: отмена, пришедшая в этот
     * момент, не прерывает ход сама, но следующее же событие агента его оборвёт.
     */
    static AcpTurnListener cancelAware(AcpTurnListener delegate, AcpClientSideConnection connection) {
        if (delegate == null) {
            return null;
        }
        return new AcpTurnListener() {
            private void abortIfCancelled() {
                if (delegate.cancelRequested()) {
                    connection.abortActiveTurn("cancelled by user");
                }
            }

            @Override
            public AcpTurnPolicy turnPolicy() {
                return delegate.turnPolicy();
            }

            @Override
            public void onThought(String chunk) {
                delegate.onThought(chunk);
                abortIfCancelled();
            }

            @Override
            public void onMessage(String chunk) {
                delegate.onMessage(chunk);
                abortIfCancelled();
            }

            @Override
            public void onUsage(ru.hgd.sdlc.domain.execution.TokenUsage usage, String source) {
                delegate.onUsage(usage, source);
            }

            @Override
            public void onToolCall(String toolCallId, String title, String kind, String status) {
                delegate.onToolCall(toolCallId, title, kind, status);
                abortIfCancelled();
            }

            @Override
            public void onToolCallUpdate(String toolCallId, String status) {
                delegate.onToolCallUpdate(toolCallId, status);
                abortIfCancelled();
            }

            @Override
            public java.util.concurrent.CompletionStage<Map<String, String>> onUserQuestion(
                    ru.hgd.sdlc.application.execution.acp.AcpUserQuestion question) {
                abortIfCancelled();
                return delegate.onUserQuestion(question);
            }

            @Override
            public boolean cancelRequested() {
                return delegate.cancelRequested();
            }
        };
    }

    @Override
    public void cancel(UUID chatId) {
        Session session = sessions.get(chatId);
        if (session != null) {
            session.getConnection().abortActiveTurn("cancelled by user");
        }
    }

    @Override
    public void evict(UUID chatId) {
        Session removed = sessions.remove(chatId);
        if (removed != null) {
            closeQuiet(removed);
        }
    }

    @Override
    public AssistantChatModels modelCatalog() {
        return assistantAcpPort.chatModelCatalog();
    }

    /**
     * Файлы настроек всех поддерживаемых агентов, а не только текущего: рантайм-агента могут сменить
     * после создания чата, и настройки прежнего агента, оставшиеся в рабочей копии, не должны
     * попасть в изменения и патч.
     */
    @Override
    public List<String> agentSettingsRelativePaths() {
        return CodingAgents.SUPPORTED.stream()
                .sorted()
                .map(agent -> CodingAgents.agentSettingsPath(Path.of(""), agent).toString().replace('\\', '/'))
                .toList();
    }

    /**
     * Запуск процесса агента и handshake идут под локом своего чата, а общий лок стора держится
     * только на учёте ёмкости: медленный старт одного чата не блокирует ходы остальных.
     */
    private Session getOrCreate(UUID chatId, Path sandboxRoot, Path repoRoot) {
        synchronized (chatLocks[Math.floorMod(chatId.hashCode(), chatLocks.length)]) {
            Session existing = sessions.get(chatId);
            if (existing != null && existing.getConnection().isAlive() && existing.tryAcquire()) {
                return existing;
            }
            if (existing != null && sessions.remove(chatId, existing)) {
                closeQuiet(existing);
            }
            UUID slot = reserveSlot();
            try {
                Session created = createSession(chatId, sandboxRoot, repoRoot);
                created.setCapacityOwner(slot);
                created.tryAcquire();
                sessions.put(chatId, created);
                log.info("repo_chat_session_spawned chat={} cwd={}", chatId, repoRoot);
                return created;
            } catch (RuntimeException ex) {
                processManager.releaseAssistantSlot(slot);
                throw ex instanceof AcpRuntimeException acp
                        ? acp
                        : new AcpRuntimeException("REPO_CHAT_AGENT_FAILED", "Agent session failed: " + ex.getMessage());
            } finally {
                spawning.decrementAndGet();
            }
        }
    }

    /** Резервирует место под новую сессию; запускаемые сейчас сессии учитываются в лимите. */
    private synchronized UUID reserveSlot() {
        int max = limits().maxSessions();
        if (max == 0) {
            throw new AcpRuntimeException("REPO_CHAT_BUSY", "Agent sessions are disabled");
        }
        if (liveSessions() + spawning.get() >= max && !evictOldestIdle()) {
            throw new AcpRuntimeException("REPO_CHAT_BUSY", "All agent sessions are busy",
                    Map.<String, Object>of("max_sessions", max));
        }
        UUID slot = UUID.randomUUID();
        try {
            processManager.acquireAssistantSlot(slot);
        } catch (AcpProcessLimitReachedException ex) {
            if (!evictOldestIdle()) {
                throw new AcpRuntimeException("REPO_CHAT_BUSY", "ACP live process capacity reached");
            }
            try {
                processManager.acquireAssistantSlot(slot);
            } catch (AcpProcessLimitReachedException retry) {
                throw new AcpRuntimeException("REPO_CHAT_BUSY", "ACP live process capacity reached");
            }
        }
        spawning.incrementAndGet();
        return slot;
    }

    // Spawn seam: тесты подменяют, чтобы не запускать настоящий агент.
    Session createSession(UUID chatId, Path sandboxRoot, Path repoRoot) {
        String agent = agentName();
        workspaceBootstrap.materializeAgentSettingsJson(agent, repoRoot);
        Duration handshakeTimeout = Duration.ofSeconds(
                Math.min(limits().turnTimeout().toSeconds(), HANDSHAKE_TIMEOUT_SECONDS));
        AcpProcessLauncher.StartedAcpProcess started = processLauncher.start(
                agent, sandboxRoot, chatId, List.of(), Map.of(), handshakeTimeout);
        try {
            AcpClientSideConnection.SessionResult created =
                    started.connection().newSession(repoRoot, handshakeTimeout);
            AcpClientSideConnection.SessionModelState models = created.models();
            Session session = new Session(started.connection(), created.sessionId(), started.process(),
                    models == null || models.availableModels() == null ? List.of() : models.availableModels(),
                    models == null ? null : models.currentModelId());
            session.setModes(created.modes());
            return session;
        } catch (RuntimeException ex) {
            processLauncher.stop(started);
            throw ex;
        }
    }

    /**
     * Переводит сессию в режим агента под ход: «План» — в его собственный режим без правок
     * (plan / read-only), «Правки» — обратно в рабочий. Политика разрешений ACP отклоняет только
     * те инструменты, на которые агент спрашивает разрешение; предразрешённые в настройках агента
     * (allow-правила) выполняются без запроса, и остановить их может лишь режим самого агента.
     * Если режима плана нет или он не переключился, ход «План» не начинается: он не должен молча
     * править файлы.
     */
    private void applyMode(UUID chatId, Session session, RepoChatMode mode) {
        AcpClientSideConnection.SessionModeState modes = session.getModes();
        List<AcpClientSideConnection.ModeInfo> available =
                modes == null || modes.availableModes() == null ? List.of() : modes.availableModes();
        String planModeId = available.stream()
                .map(AcpClientSideConnection.ModeInfo::id)
                .filter(id -> id != null && PLAN_MODE_IDS.contains(id.toLowerCase(Locale.ROOT)))
                .findFirst()
                .orElse(null);
        if (planModeId == null) {
            if (mode == RepoChatMode.PLAN) {
                // без режима агента «План» держится только на запросах разрешений, а инструменты,
                // предразрешённые в настройках агента, выполнятся молча — read-only не гарантирован
                log.warn("repo chat {}: agent exposes no plan/read-only session mode, plan turn refused", chatId);
                throw new AcpRuntimeException("REPO_CHAT_PLAN_UNSUPPORTED",
                        "The coding agent has no read-only (plan) mode; use the edit mode");
            }
            return;
        }
        String target = mode == RepoChatMode.PLAN ? planModeId : editModeId(modes, available, planModeId);
        if (target == null) {
            return;
        }
        try {
            session.getConnection().setMode(session.getSessionId(), target, SET_MODEL_TIMEOUT);
        } catch (RuntimeException ex) {
            log.warn("repo chat {} set_mode({}) failed: {}", chatId, target, ex.toString());
            throw new AcpRuntimeException("REPO_CHAT_AGENT_FAILED", "Failed to switch the agent to "
                    + (mode == RepoChatMode.PLAN ? "plan" : "edit") + " mode");
        }
    }

    /** Рабочий режим для «Правок»: исходный режим сессии, а если она стартовала в плане — default/первый другой. */
    private static String editModeId(AcpClientSideConnection.SessionModeState modes,
                                     List<AcpClientSideConnection.ModeInfo> available, String planModeId) {
        String initial = modes.currentModeId();
        if (initial != null && !initial.equals(planModeId)) {
            return initial;
        }
        List<String> others = available.stream()
                .map(AcpClientSideConnection.ModeInfo::id)
                .filter(id -> id != null && !id.equals(planModeId))
                .toList();
        return others.contains("default") ? "default" : others.isEmpty() ? null : others.get(0);
    }

    private void applyModel(Session session, String model) {
        if (model == null || model.equals(session.getCurrentModelId())) {
            return;
        }
        List<AcpClientSideConnection.ModelInfo> available = session.getAvailableModels();
        if (!available.isEmpty() && available.stream().noneMatch(m -> model.equals(m.modelId()))) {
            return;
        }
        try {
            session.getConnection().setModel(session.getSessionId(), model, SET_MODEL_TIMEOUT);
            session.setCurrentModelId(model);
        } catch (Exception ex) {
            log.warn("repo chat set_model failed; keeping current model: {}", ex.toString());
        }
    }

    private int liveSessions() {
        return (int) sessions.values().stream().filter(s -> s.getConnection().isAlive()).count();
    }

    private boolean evictOldestIdle() {
        List<Map.Entry<UUID, Session>> idle = sessions.entrySet().stream()
                .filter(entry -> entry.getValue().getConnection().isAlive()
                        && !entry.getValue().getConnection().hasActiveTurn())
                .sorted(java.util.Comparator.comparingLong(entry -> entry.getValue().getLastUsedMillis()))
                .toList();
        for (Map.Entry<UUID, Session> entry : idle) {
            // занятая сессия (ход готовится или идёт) не вытесняется; retire атомарно закрывает её для новых ходов
            if (entry.getValue().tryRetire()) {
                sessions.remove(entry.getKey(), entry.getValue());
                closeQuiet(entry.getValue());
                return true;
            }
        }
        return false;
    }

    @Scheduled(fixedDelay = 60_000L)
    void sweepIdleSessions() {
        long cutoff = System.currentTimeMillis() - limits().turnTimeout().toMillis();
        for (Map.Entry<UUID, Session> entry : sessions.entrySet()) {
            Session session = entry.getValue();
            AcpClientSideConnection connection = session.getConnection();
            boolean idle = !connection.hasActiveTurn() && session.getLastUsedMillis() < cutoff && session.tryRetire();
            if ((!connection.isAlive() || idle) && sessions.remove(entry.getKey(), session)) {
                closeQuiet(session);
            }
        }
    }

    @PreDestroy
    public synchronized void shutdown() {
        sessions.values().forEach(this::closeQuiet);
        sessions.clear();
    }

    private void closeQuiet(Session session) {
        try {
            processManager.destroyProcessTree(session.getProcess());
        } catch (Exception ex) {
            log.debug("repo chat process tree destroy failed: {}", ex.getMessage());
        }
        try {
            session.getConnection().close();
        } catch (Exception ignored) {
            // соединение уже закрыто
        }
        UUID owner = session.takeCapacityOwner();
        if (owner != null) {
            processManager.releaseAssistantSlot(owner);
        }
    }

    /**
     * Срок хода — как у AI-ноды ({@code ai_timeout_seconds}) плюс запас на ожидание ответа
     * пользователя на вопрос агента.
     */
    Duration turnDeadline() {
        return Duration.ofSeconds(Math.max(60, settingsService.getAiTimeoutSeconds()))
                .plus(QUESTION_ALLOWANCE);
    }

    private String agentName() {
        String agent = TextUtil.trimToNull(settingsService.getRuntimeCodingAgent());
        return agent == null ? "claude" : CodingAgents.isSupported(agent) ? agent : "qwen";
    }

    private AssistantLimits limits() {
        return AssistantLimits.from(settingsService);
    }

    @Getter
    static final class Session {
        private final AcpClientSideConnection connection;
        private final String sessionId;
        private final Process process;
        private final List<AcpClientSideConnection.ModelInfo> availableModels;
        @Setter
        private volatile String currentModelId;
        @Setter
        private volatile long lastUsedMillis = System.currentTimeMillis();
        private volatile UUID capacityOwner;
        /** Режимы сессии агента на момент создания; null — агент их не объявил. */
        @Setter
        private volatile AcpClientSideConnection.SessionModeState modes;
        Session(AcpClientSideConnection connection, String sessionId, Process process,
                List<AcpClientSideConnection.ModelInfo> availableModels, String currentModelId) {
            this.connection = connection;
            this.sessionId = sessionId;
            this.process = process;
            this.availableModels = availableModels;
            this.currentModelId = currentModelId;
        }

        void setCapacityOwner(UUID owner) {
            this.capacityOwner = owner;
        }

        /** Число ходов, которые держат сессию (подготовка и сам ход). */
        private int inUse;
        /** Сессия выбрана на вытеснение: новые ходы её не берут. */
        private boolean retired;

        /** Занимает сессию под ход; false — сессию уже вытесняют. */
        synchronized boolean tryAcquire() {
            if (retired) {
                return false;
            }
            inUse++;
            return true;
        }

        synchronized void release() {
            if (inUse > 0) {
                inUse--;
            }
        }

        /** Помечает свободную сессию к вытеснению; false — сессия занята ходом. */
        synchronized boolean tryRetire() {
            if (inUse > 0) {
                return false;
            }
            retired = true;
            return true;
        }

        /** Промпт с историей ещё не отправлялся в эту сессию агента. */
        private boolean historyPending = true;

        /** true ровно один раз — для первого промпта, отправляемого в сессию. */
        synchronized boolean takeHistoryDelivery() {
            boolean pending = historyPending;
            historyPending = false;
            return pending;
        }

        synchronized UUID takeCapacityOwner() {
            UUID owner = capacityOwner;
            capacityOwner = null;
            return owner;
        }
    }
}
