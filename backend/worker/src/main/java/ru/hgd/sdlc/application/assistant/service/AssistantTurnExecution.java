package ru.hgd.sdlc.application.assistant.service;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.model.TurnContext;
import ru.hgd.sdlc.application.assistant.port.in.AssistantTurns;
import ru.hgd.sdlc.application.assistant.port.out.AssistantAcpPort;
import ru.hgd.sdlc.application.assistant.port.out.AssistantTurnArtifacts;
import ru.hgd.sdlc.application.assistant.port.out.AssistantTurnHistory;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.exception.AcpClientErrors;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Runs a turn on the already selected local owner. */
@RequiredArgsConstructor
public class AssistantTurnExecution implements AssistantTurns {
    private static final int IDEMPOTENCY_KEY_MAX_LENGTH = 120;
    private static final long RATE_LIMIT_RETRY_AFTER_SECONDS = 2L;

    private final AssistantAcpPort assistantAcpPort;
    private final AssistantTurnHistory chatService;
    private final AssistantStreamHandler streamHandler;
    private final AuthorizationService authorizationService;
    private final AssistantTurnArtifacts benchmarkArtifacts;
    @Value(WorkerExecutionMode.V2_EXPRESSION)
    private boolean owned;
    /** Контекст запроса журнала действий: необязателен — исполнитель собирается вручную в тестах без запроса. */
    @Autowired(required = false)
    private ActivityRequestContextPort requestContext;
    private final Set<UUID> activeConversations = ConcurrentHashMap.newKeySet();

    @Override
    public Reply chat(UUID id, ChatContext context, String idempotencyKey, User user) {
        chatService.requireAssistantKind(id, user.getId());
        AssistantTurnInput.validateTurnInput(context);
        String message = context.message();
        String idemKey = normalizeKey(idempotencyKey);

        Optional<String> replayed = chatService.findIdempotentReply(id, idemKey);
        if (replayed.isPresent()) {
            markReplayed();
            return new Reply(replayed.get(), Instant.now().toString());
        }

        if (!tryAcquire(id, user)) {
            throw new AcpRuntimeException(
                    "ACP_ASSISTANT_BUSY",
                    "A turn is already in progress; please retry shortly.",
                    Map.of("retry_after_seconds", RATE_LIMIT_RETRY_AFTER_SECONDS));
        }

        long started = System.nanoTime();
        AssistantScreen screen = screenOf(context);
        boolean accepted = false;
        try {
            Optional<String> raced = persistUserMessage(id, user, message, idemKey);
            if (raced.isPresent()) {
                markReplayed();
                return new Reply(raced.get(), Instant.now().toString());
            }
            accepted = true;
            Warmth warmth = resolveWarmth(id.toString(), user);
            refreshAdminArtifacts(user, id.toString());
            assistantAcpPort.replaceBenchmarkArtifacts(id.toString(), benchmarkFiles(context, user));
            String composed = chatService.buildPromptWithHistory(id, user, context, warmth.includeHistory(), warmth.dedup());
            String reply = assistantAcpPort.ask(id.toString(), composed, context.model());
            String persisted = chatService.saveAgentReply(id, reply, idemKey);
            AssistantStreamHandler.logTurnEvent("ok", user.getId(), id, screen,
                    entityCount(context), message.length(), reply == null ? 0 : reply.length(),
                    (System.nanoTime() - started) / 1_000_000L, "end_turn", null);
            return new Reply(persisted, Instant.now().toString());
        } catch (RuntimeException ex) {
            if (!accepted) {
                throw ex;
            }
            // Flag the error reply so idempotency excludes it — same-key retry re-runs the agent.
            chatService.saveAgentReply(id, AcpClientErrors.safeErrorMessage(ex), true, idemKey);
            AssistantStreamHandler.logTurnEvent("error", user.getId(), id, screen,
                    entityCount(context), message.length(), 0,
                    (System.nanoTime() - started) / 1_000_000L, null, AcpClientErrors.errorCode(ex));
            if (ex instanceof AcpRuntimeException) {
                throw AcpClientErrors.rewrapForClient(ex);
            }
            throw ex;
        } finally {
            release(id, user);
        }
    }

    @Override
    public Stream stream(UUID id, ChatContext context, String idempotencyKey, User user) {
        chatService.requireAssistantKind(id, user.getId());
        try {
            AssistantTurnInput.validateTurnInput(context);
        } catch (ValidationException ex) {
            return out -> streamHandler.writeError(out, "validation_error", ex.getMessage());
        }
        String message = context.message();
        String idemKey = normalizeKey(idempotencyKey);

        Optional<String> replayed = chatService.findIdempotentReply(id, idemKey);
        if (replayed.isPresent()) {
            markReplayed();
            return out -> streamHandler.emitCachedReply(out, replayed.get());
        }

        AssistantScreen screen = screenOf(context);
        String sessionKey = id.toString();
        long started = System.nanoTime();
        // Acquire/release deferred into the async body so the per-user turn permit is held in one context (no pinned permit if Spring never dispatches the body).
        return out -> {
            if (!tryAcquire(id, user)) {
                streamHandler.writeError(out, "ACP_ASSISTANT_BUSY", "A turn is already in progress; please retry shortly.");
                return;
            }
            try {
                Optional<String> raced = persistUserMessage(id, user, message, idemKey);
                if (raced.isPresent()) {
                    streamHandler.emitCachedReply(out, raced.get());
                    return;
                }
                Warmth warmth = resolveWarmth(sessionKey, user);
                refreshAdminArtifacts(user, sessionKey);
                assistantAcpPort.replaceBenchmarkArtifacts(sessionKey, benchmarkFiles(context, user));
                String composed = chatService.buildPromptWithHistory(id, user, context, warmth.includeHistory(), warmth.dedup());
                // streamTurn owns its terminal line and never rethrows; only the pre-stream phases above
                // need the catch below to preserve exactly-one-terminal over the committed 200/NDJSON.
                streamHandler.streamTurn(new AssistantStreamHandler.StreamTurnRequest(
                        out,
                        sessionKey,
                        composed,
                        id,
                        message,
                        user.getId(),
                        screen,
                        context.entityIds(),
                        started,
                        idemKey,
                        (key, prompt, listener) -> assistantAcpPort.askStreaming(key, prompt, context.model(), listener),
                        key -> assistantAcpPort.cancel(key)));
            } catch (Exception ex) {
                // 200 + NDJSON is already committed, so GlobalExceptionHandler cannot intercept this; emit
                // exactly one in-band terminal so the client never hangs on EOF with no done/error event.
                String code;
                String msg;
                if (ex instanceof AcpRuntimeException acp) {
                    code = acp.getErrorCode() != null ? acp.getErrorCode() : "acp_error";
                    msg = AcpClientErrors.safeErrorMessage(acp);
                } else if (ex instanceof ConflictException) {
                    code = "ACP_TURN_ALREADY_ACTIVE";
                    msg = AcpClientErrors.safeMessageForCode(code);
                } else if (ex instanceof NotFoundException) {
                    code = "not_found";
                    msg = "Conversation not found.";
                } else {
                    code = "acp_error";
                    msg = AcpClientErrors.safeErrorMessage(ex);
                }
                streamHandler.writeError(out, code, msg);
            } finally {
                release(id, user);
            }
        };
    }

    /** Ответ взят из сохранённого: ход в этом запросе не выполнялся, и журнал не пишет его как новое действие. */
    private void markReplayed() {
        if (requestContext != null) {
            requestContext.markReplayed();
        }
    }

    private Optional<String> persistUserMessage(UUID id, User user, String message, String key) {
        return owned ? chatService.persistOwnedUserMessage(id, user.getId(), message, key)
                : chatService.persistUserMessage(id, message, key);
    }

    private boolean tryAcquire(UUID id, User user) {
        if (!assistantAcpPort.tryAcquireUserTurn(user.getId().toString())) {
            return false;
        }
        if (!owned || activeConversations.add(id)) {
            return true;
        }
        assistantAcpPort.releaseUserTurn(user.getId().toString());
        return false;
    }

    private void release(UUID id, User user) {
        if (owned) {
            activeConversations.remove(id);
        }
        assistantAcpPort.releaseUserTurn(user.getId().toString());
    }

    // Warmth is derived from the same acquire() that resolves the session, narrowing the TOCTOU to the acquire→ask window (#6).
    private Warmth resolveWarmth(String sessionKey, User user) {
        TurnContext turnContext = assistantAcpPort.acquire(sessionKey);
        return new Warmth(turnContext.freshlyCreated(), turnContext.dedup());
    }

    // Свежесть лог-артефактов в воркспейсе ассистента (срез лога + закрытый скилл):
    // обновляется перед каждым user-turn, строго под гейтом canViewAppLogs — иначе
    // пользователь без operator-прав получит логи платформы через ассистента.
    // Ошибки глушатся в SessionStore.
    private Map<String, String> benchmarkFiles(ChatContext context, User user) {
        if (benchmarkArtifacts != null) {
            return benchmarkArtifacts.files(context, user);
        }
        if (screenOf(context) == AssistantScreen.BENCHMARK) {
            throw new ValidationException("Benchmark context is unavailable on the assigned assistant worker");
        }
        return Map.of();
    }

    private void refreshAdminArtifacts(User user, String sessionKey) {
        if (authorizationService.canViewAppLogs(user)) {
            assistantAcpPort.refreshAdminArtifacts(sessionKey);
        }
    }

    public static String normalizeKey(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() > IDEMPOTENCY_KEY_MAX_LENGTH
                ? trimmed.substring(0, IDEMPOTENCY_KEY_MAX_LENGTH)
                : trimmed;
    }

    private static AssistantScreen screenOf(ChatContext context) {
        return context.ui() != null ? context.ui().screen() : null;
    }

    private static int entityCount(ChatContext context) {
        return context.entityIds() == null ? 0 : context.entityIds().size();
    }

    private record Warmth(boolean includeHistory, ContextDedup dedup) {}
}
