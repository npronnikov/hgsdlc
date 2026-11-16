package ru.hgd.sdlc.adapters.plugin.agent.acp;

import ru.hgd.sdlc.application.execution.acp.AcpTurnListener;
import ru.hgd.sdlc.application.execution.acp.AcpTurnPolicy;
import ru.hgd.sdlc.domain.execution.TokenUsage;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Обёртка слушателя turn-а: следит за контекстом по потоку token_usage и при
 * достижении порога от окна модели отменяет текущий turn ({@code session/cancel});
 * компактизация и продолжение задачи — в адаптере. Метрика заполнения —
 * {@code input + output} последнего LLM-вызова: следующий запрос агента
 * понесёт примерно столько контекста.
 */
final class AcpContextCompactionWatch {

    private final AcpClientSideConnection connection;
    private final String sessionId;
    private final long thresholdTokens;
    private final AtomicLong contextTokens = new AtomicLong();
    private final AtomicBoolean compactionTriggered = new AtomicBoolean();

    AcpContextCompactionWatch(
            AcpClientSideConnection connection,
            String sessionId,
            long windowTokens,
            int thresholdPercent
    ) {
        this.connection = connection;
        this.sessionId = sessionId;
        this.thresholdTokens = windowTokens * Math.min(100, Math.max(1, thresholdPercent)) / 100;
    }

    AcpTurnListener wrap(AcpTurnListener delegate) {
        return new AcpTurnListener() {
            @Override
            public AcpTurnPolicy turnPolicy() {
                return delegate.turnPolicy();
            }

            @Override
            public void onThought(String chunk) {
                delegate.onThought(chunk);
            }

            @Override
            public void onMessage(String chunk) {
                delegate.onMessage(chunk);
            }

            @Override
            public void onUsage(TokenUsage usage, String source) {
                delegate.onUsage(usage, source);
                track(usage);
            }

            @Override
            public void onToolCall(String toolCallId, String title, String kind, String status) {
                delegate.onToolCall(toolCallId, title, kind, status);
            }

            @Override
            public void onToolCallUpdate(String toolCallId, String status) {
                delegate.onToolCallUpdate(toolCallId, status);
            }
        };
    }

    private void track(TokenUsage usage) {
        if (!usage.known()) {
            return;
        }
        long total = Math.max(0, usage.inputTokens()) + Math.max(0, usage.outputTokens());
        contextTokens.set(total);
        if (total >= thresholdTokens && compactionTriggered.compareAndSet(false, true)) {
            // cancel завершает текущий turn (stopReason=cancelled); компактизация — в адаптере
            connection.cancel(sessionId);
        }
    }

    /** true, если порог был достигнут и cancel уже отправлен. */
    boolean compactionTriggered() {
        return compactionTriggered.get();
    }

    long contextTokens() {
        return contextTokens.get();
    }

    long thresholdTokens() {
        return thresholdTokens;
    }
}
