package ru.hgd.sdlc.application.execution.acp;

import ru.hgd.sdlc.domain.execution.TokenUsage;

import java.util.Map;
import java.util.concurrent.CompletionStage;

public interface AcpTurnListener {
    AcpTurnPolicy turnPolicy();

    default void onThought(String chunk) {
    }

    default void onMessage(String chunk) {
    }

    default void onUsage(TokenUsage usage, String source) {
    }

    default void onToolCall(String toolCallId, String title, String kind, String status) {
    }

    default void onToolCallUpdate(String toolCallId, String status) {
    }

    /**
     * Вопрос агента к пользователю. Слушатель, умеющий спросить человека, возвращает ответ
     * асинхронно: {@code {"0": "ответ", ...}} по индексам вопросов, либо {@code null} — пользователь
     * отказался отвечать. {@code null} вместо stage (по умолчанию) — вопросы не поддерживаются,
     * запрос обрабатывается обычной политикой хода.
     */
    default CompletionStage<Map<String, String>> onUserQuestion(AcpUserQuestion question) {
        return null;
    }

    /**
     * Владелец хода уже запросил его остановку. Адаптер проверяет признак до отправки промпта
     * (отмена могла прийти, пока поднималась сессия агента) и на событиях хода.
     */
    default boolean cancelRequested() {
        return false;
    }
}
