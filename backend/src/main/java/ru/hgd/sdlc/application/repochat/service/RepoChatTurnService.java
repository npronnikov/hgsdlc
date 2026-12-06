package ru.hgd.sdlc.application.repochat.service;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.application.execution.acp.AcpUserQuestion;
import ru.hgd.sdlc.application.execution.exception.AcpRuntimeException;
import ru.hgd.sdlc.application.repochat.port.out.RepoChatAgentPort;
import ru.hgd.sdlc.application.repochat.port.out.RepoChatMessageRepository;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.repochat.RepoChatEntity;
import ru.hgd.sdlc.domain.repochat.RepoChatMessageEntity;
import ru.hgd.sdlc.domain.repochat.RepoChatMessageRole;
import ru.hgd.sdlc.domain.repochat.RepoChatMode;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Ходы агента в чате. Ход выполняется в фоне и не зависит от HTTP-соединения: клиент
 * подписывается на {@link RepoChatLiveTurn}, а уход со страницы снимает только подписку.
 * Прервать ход можно лишь явно ({@link #cancel}). Один ход на чат.
 */
@Slf4j
@Service
public class RepoChatTurnService {
    static final int MESSAGE_MAX_CHARS = 32_000;
    static final int HISTORY_MESSAGES = 20;
    static final int HISTORY_MESSAGE_MAX_CHARS = 4_000;
    static final String INTERRUPTED_NOTE = "\n\n_[ответ прерван]_";
    static final String CANCELLED = "cancelled";
    /** Сколько агент ждёт ответа на вопрос; дальше вопрос считается пропущенным. */
    static final long QUESTION_WAIT_MINUTES = 30;

    private final RepoChatService chatService;
    private final RepoChatMessageRepository messages;
    private final RepoChatAgentPort agentPort;
    private final Map<UUID, RepoChatLiveTurn> activeTurns = new ConcurrentHashMap<>();
    private final Map<UUID, PendingQuestion> pendingQuestions = new ConcurrentHashMap<>();
    // Свой пул: ход длится минутами и не должен занимать общий executor рантайма. Размер
    // ограничен сверху числом ACP-сессий (один ход на чат, сессии лимитируются адаптером).
    private final ExecutorService turnExecutor = Executors.newCachedThreadPool(new TurnThreadFactory());

    public RepoChatTurnService(
            RepoChatService chatService,
            RepoChatMessageRepository messages,
            RepoChatAgentPort agentPort
    ) {
        this.chatService = chatService;
        this.messages = messages;
        this.agentPort = agentPort;
    }

    public RepoChatEntity createChat(User user, UUID projectId, String alias, String branch, String title,
                                     String message, RepoChatMode mode, String model) {
        String text = message == null ? null : validateMessage(message);
        var preparation = chatService.createPreparing(user, projectId, alias, branch, title);
        RepoChatEntity chat = preparation.chat();
        if (text == null) {
            chatService.prepareAsync(preparation);
            return chat;
        }
        UUID id = chat.getId();
        RepoChatLiveTurn turn = new RepoChatLiveTurn();
        RepoChatMode effectiveMode = mode == null ? RepoChatMode.PLAN : mode;
        try {
            save(id, RepoChatMessageRole.USER, effectiveMode, text, false);
        } catch (RuntimeException ex) {
            chatService.delete(user, id);
            throw ex;
        }
        activeTurns.put(id, turn);
        chatService.prepareAsync(preparation).thenAcceptAsync(ready -> {
            if (ready && !turn.cancelRequested()) {
                runTurn(chatService.requireReady(user, id), text, null, effectiveMode, TextUtil.trimToNull(model), turn);
            } else {
                if (ready) saveQuietly(id, effectiveMode, INTERRUPTED_NOTE, false);
                activeTurns.remove(id, turn);
                turn.publish(RepoChatTurnEvent.done(CANCELLED));
            }
        }, turnExecutor).exceptionally(error -> {
            log.warn("repo chat {} initial turn failed", id, error);
            saveQuietly(id, effectiveMode, "Agent turn failed", true);
            activeTurns.remove(id, turn);
            turn.publish(RepoChatTurnEvent.error("REPO_CHAT_AGENT_FAILED", "Agent turn failed"));
            return null;
        });
        return chat;
    }

    private static String validateMessage(String message) {
        String text = TextUtil.trimToNull(message);
        if (text == null) {
            throw new ValidationException("message is required");
        }
        if (text.length() > MESSAGE_MAX_CHARS) {
            throw new ValidationException("message is too long");
        }
        return text;
    }

    @PreDestroy
    void shutdown() {
        turnExecutor.shutdownNow();
    }

    /**
     * Сохраняет сообщение пользователя и запускает ход в фоне.
     *
     * @throws ConflictException если в чате уже идёт ход
     */
    public RepoChatLiveTurn startTurn(User user, UUID chatId, String message, RepoChatMode mode, String model) {
        RepoChatEntity chat = chatService.requireReady(user, chatId);
        String text = validateMessage(message);
        RepoChatLiveTurn turn = new RepoChatLiveTurn();
        if (activeTurns.putIfAbsent(chatId, turn) != null) {
            throw new ConflictException("REPO_CHAT_BUSY: a turn is already in progress in this chat");
        }
        RepoChatMode effectiveMode = mode == null ? RepoChatMode.PLAN : mode;
        try {
            // история берётся до сохранения нового сообщения: оно уходит в промпт отдельно
            String history = historyPrompt(chatId);
            save(chatId, RepoChatMessageRole.USER, effectiveMode, text, false);
            chatService.touch(chatId, text);
            turnExecutor.execute(() -> runTurn(chat, text, history, effectiveMode, TextUtil.trimToNull(model), turn));
        } catch (RuntimeException ex) {
            activeTurns.remove(chatId, turn);
            throw ex;
        }
        return turn;
    }

    /** Идущий ход чата владельца (для повторного подключения после ухода со страницы). */
    public Optional<RepoChatLiveTurn> activeTurn(User user, UUID chatId) {
        chatService.requireOwned(user, chatId);
        return Optional.ofNullable(activeTurns.get(chatId));
    }

    public boolean isTurnActive(UUID chatId) {
        return activeTurns.containsKey(chatId);
    }

    public void cancel(User user, UUID chatId) {
        chatService.requireOwned(user, chatId);
        RepoChatLiveTurn turn = activeTurns.get(chatId);
        if (turn != null) {
            // адаптер обрывает ход исключением: по этой отметке runTurn отличит остановку от сбоя
            turn.requestCancel();
        }
        releaseQuestion(chatId);
        agentPort.cancel(chatId);
    }

    /**
     * Удаляет чат. Идущий ход сначала помечается остановленным: эвикция процесса агента оборвёт
     * его, и он завершится как отменённый, а не как сбой агента.
     */
    public void deleteChat(User user, UUID chatId) {
        chatService.requireOwned(user, chatId);
        RepoChatLiveTurn turn = activeTurns.get(chatId);
        if (turn != null) {
            turn.requestCancel();
        }
        releaseQuestion(chatId);
        chatService.delete(user, chatId);
    }

    public boolean isAwaitingAnswer(UUID chatId) {
        return pendingQuestions.containsKey(chatId);
    }

    /**
     * Ответ пользователя на вопрос агента. {@code answers == null} — пропустить вопрос: агент
     * продолжит без ответа.
     */
    public void answerQuestion(User user, UUID chatId, String questionId, Map<String, String> answers) {
        chatService.requireOwned(user, chatId);
        PendingQuestion pending = pendingQuestions.get(chatId);
        if (pending == null || !pending.id().equals(questionId)) {
            throw new NotFoundException("Question not found: " + questionId);
        }
        if (answers != null) {
            int count = pending.question().questions().size();
            for (Map.Entry<String, String> entry : answers.entrySet()) {
                if (!isQuestionIndex(entry.getKey(), count)) {
                    throw new ValidationException("Unknown question index: " + entry.getKey());
                }
                if (entry.getValue() == null || entry.getValue().isBlank()) {
                    throw new ValidationException("Answer must not be empty: " + entry.getKey());
                }
                if (entry.getValue().length() > MESSAGE_MAX_CHARS) {
                    throw new ValidationException("Answer is too long: " + entry.getKey());
                }
            }
            if (answers.isEmpty()) {
                throw new ValidationException("answers must not be empty");
            }
        }
        if (!pending.future().complete(answers == null ? null : Map.copyOf(answers))) {
            throw new ConflictException("Question is already closed: " + questionId);
        }
    }

    void runTurn(RepoChatEntity chat, String message, String history, RepoChatMode mode, String model,
                 RepoChatLiveTurn turn) {
        UUID chatId = chat.getId();
        StringBuilder reply = new StringBuilder();
        // терминал по умолчанию — на случай Error: чат не должен остаться «занятым» навсегда
        RepoChatTurnEvent terminal = RepoChatTurnEvent.error("REPO_CHAT_AGENT_FAILED", "Agent turn failed");
        try {
            String stopReason = agentPort.prompt(chatId, chatService.sandboxRoot(chat), chatService.repoRoot(chat),
                    message, history, mode, model, publishingListener(chatId, turn, reply));
            boolean interrupted = turn.cancelRequested() || CANCELLED.equalsIgnoreCase(stopReason);
            save(chatId, RepoChatMessageRole.AGENT, mode, interrupted ? replyOf(reply) + INTERRUPTED_NOTE : replyOf(reply), false);
            terminal = RepoChatTurnEvent.done(turn.cancelRequested() ? CANCELLED : stopReason);
        } catch (RuntimeException ex) {
            if (turn.cancelRequested()) {
                // остановка пользователем — штатный конец хода, а не ошибка агента
                saveQuietly(chatId, mode, replyOf(reply) + INTERRUPTED_NOTE, false);
                terminal = RepoChatTurnEvent.done(CANCELLED);
            } else {
                String code = ex instanceof AcpRuntimeException acp && acp.getErrorCode() != null
                        ? acp.getErrorCode() : "REPO_CHAT_AGENT_FAILED";
                String safe = safeMessage(ex);
                log.warn("repo chat {} turn failed [{}]: {}", chatId, code, ex.getMessage());
                saveQuietly(chatId, mode, reply.isEmpty() ? safe : replyOf(reply) + INTERRUPTED_NOTE, true);
                terminal = RepoChatTurnEvent.error(code, safe);
            }
        } finally {
            releaseQuestion(chatId);
            // ответ уже в истории: клиент, получивший терминал, перечитает её с ответом
            activeTurns.remove(chatId, turn);
            turn.publish(terminal);
        }
        try {
            chatService.touch(chatId, null);
        } catch (RuntimeException ex) {
            log.debug("repo chat {} touch failed: {}", chatId, ex.getMessage());
        }
    }

    /** Недавняя история для свежей сессии агента (после простоя или рестарта); пусто для нового чата. */
    String historyPrompt(UUID chatId) {
        List<RepoChatMessageEntity> latest = messages.findLatestByChatId(chatId, HISTORY_MESSAGES);
        if (latest.isEmpty()) {
            return null;
        }
        StringBuilder prompt = new StringBuilder(
                "Ниже — предыдущие сообщения этого чата (контекст; рабочая копия уже содержит сделанные изменения).\n");
        for (RepoChatMessageEntity item : latest) {
            prompt.append(item.getRole() == RepoChatMessageRole.USER ? "\nПользователь: " : "\nАгент: ")
                    .append(TextUtil.truncate(item.getContent(), HISTORY_MESSAGE_MAX_CHARS));
        }
        prompt.append("\n\n---\nНовое сообщение пользователя:");
        return prompt.toString();
    }

    private AcpTurnListener publishingListener(UUID chatId, RepoChatLiveTurn turn, StringBuilder reply) {
        return new AcpTurnListener() {
            @Override
            public AcpTurnPolicy turnPolicy() {
                return AcpTurnPolicy.REPO_CHAT;
            }

            @Override
            public boolean cancelRequested() {
                return turn.cancelRequested();
            }

            @Override
            public void onMessage(String chunk) {
                if (chunk == null) {
                    return;
                }
                synchronized (reply) {
                    reply.append(chunk);
                }
                turn.publish(RepoChatTurnEvent.message(chunk));
            }

            @Override
            public void onToolCall(String toolCallId, String title, String kind, String status) {
                turn.publish(RepoChatTurnEvent.toolCall(toolCallId, title, kind, status));
            }

            @Override
            public void onToolCallUpdate(String toolCallId, String status) {
                turn.publish(RepoChatTurnEvent.toolCallUpdate(toolCallId, status));
            }

            @Override
            public CompletionStage<Map<String, String>> onUserQuestion(AcpUserQuestion question) {
                return askUser(chatId, turn, reply, question);
            }
        };
    }

    /** Публикует вопрос и ждёт ответа пользователя; вопрос и ответ попадают в текст ответа агента. */
    private CompletionStage<Map<String, String>> askUser(UUID chatId, RepoChatLiveTurn turn, StringBuilder reply,
                                                         AcpUserQuestion question) {
        PendingQuestion pending = new PendingQuestion(UUID.randomUUID().toString(), question, new CompletableFuture<>());
        PendingQuestion previous = pendingQuestions.put(chatId, pending);
        if (previous != null) {
            previous.future().complete(null);
        }
        pending.future().completeOnTimeout(null, QUESTION_WAIT_MINUTES, TimeUnit.MINUTES);
        turn.publish(RepoChatTurnEvent.question(pending.id(), question.questions()));
        return pending.future().whenComplete((answers, failure) -> {
            pendingQuestions.remove(chatId, pending);
            synchronized (reply) {
                reply.append(questionTranscript(question, failure == null ? answers : null));
            }
            turn.publish(RepoChatTurnEvent.questionAnswered(pending.id(), failure == null && answers != null));
        });
    }

    /** Markdown-след вопроса в истории чата. */
    static String questionTranscript(AcpUserQuestion question, Map<String, String> answers) {
        StringBuilder text = new StringBuilder("\n\n");
        for (int index = 0; index < question.questions().size(); index++) {
            AcpUserQuestion.Question item = question.questions().get(index);
            text.append("> **Вопрос агента");
            if (item.header() != null && !item.header().isBlank()) {
                text.append(" · ").append(item.header());
            }
            text.append(":** ").append(item.question()).append('\n');
            String answer = answers == null ? null : answers.get(String.valueOf(index));
            text.append("> **Ответ:** ").append(answer == null ? "_без ответа_" : answer).append("\n>\n");
        }
        return text.append('\n').toString();
    }

    private void releaseQuestion(UUID chatId) {
        PendingQuestion pending = pendingQuestions.get(chatId);
        if (pending != null) {
            pending.future().complete(null);
        }
    }

    private static boolean isQuestionIndex(String key, int count) {
        if (key == null || key.isEmpty() || key.length() > 2) {
            return false;
        }
        for (char c : key.toCharArray()) {
            if (!Character.isDigit(c)) {
                return false;
            }
        }
        int index = Integer.parseInt(key);
        return index < count && String.valueOf(index).equals(key);
    }

    private record PendingQuestion(String id, AcpUserQuestion question, CompletableFuture<Map<String, String>> future) {
    }

    private static String replyOf(StringBuilder reply) {
        synchronized (reply) {
            return reply.toString();
        }
    }

    private void saveQuietly(UUID chatId, RepoChatMode mode, String content, boolean error) {
        try {
            save(chatId, RepoChatMessageRole.AGENT, mode, content, error);
        } catch (RuntimeException ex) {
            log.warn("repo chat {} failed to persist agent error reply: {}", chatId, ex.getMessage());
        }
    }

    private void save(UUID chatId, RepoChatMessageRole role, RepoChatMode mode, String content, boolean error) {
        if (role == RepoChatMessageRole.AGENT && !chatService.isActive(chatId)) {
            // чат удалён во время хода: ответ некому показывать
            return;
        }
        messages.save(RepoChatMessageEntity.builder()
                .id(UUID.randomUUID())
                .chatId(chatId)
                .role(role)
                .mode(mode)
                .content(content == null ? "" : content)
                .errorFlag(error)
                .createdAt(Instant.now())
                .build());
    }

    private static String safeMessage(RuntimeException ex) {
        if (ex instanceof AcpRuntimeException || ex instanceof ValidationException) {
            String text = TextUtil.trimToNull(ex.getMessage());
            return TextUtil.truncate(text == null ? "Agent turn failed" : text, 1000);
        }
        return "Agent turn failed";
    }

    private static final class TurnThreadFactory implements java.util.concurrent.ThreadFactory {
        private final AtomicInteger counter = new AtomicInteger();

        @Override
        public Thread newThread(Runnable runnable) {
            Thread thread = new Thread(runnable, "repo-chat-turn-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }
    }
}
