package ru.hgd.sdlc.application.repochat.service;

import ru.hgd.sdlc.application.execution.acp.AcpUserQuestion;

import java.util.List;

/**
 * Событие хода агента: {@code message}, {@code tool_call}, {@code tool_call_update}, {@code question},
 * {@code question_answered}, {@code done}, {@code error}. Незаполненные поля — {@code null}.
 */
public record RepoChatTurnEvent(
        String type,
        String text,
        String id,
        String title,
        String kind,
        String status,
        String stopReason,
        String code,
        String message,
        List<AcpUserQuestion.Question> questions
) {
    public static RepoChatTurnEvent message(String text) {
        return of("message", text, null, null, null, null);
    }

    public static RepoChatTurnEvent toolCall(String id, String title, String kind, String status) {
        return of("tool_call", null, id, title, kind, status);
    }

    public static RepoChatTurnEvent toolCallUpdate(String id, String status) {
        return of("tool_call_update", null, id, null, null, status);
    }

    /** Агент ждёт ответа пользователя; {@code id} — идентификатор вопроса для ответа. */
    public static RepoChatTurnEvent question(String id, List<AcpUserQuestion.Question> questions) {
        return new RepoChatTurnEvent("question", null, id, null, null, null, null, null, null, questions);
    }

    /** Вопрос закрыт: {@code status} — {@code answered} или {@code skipped}. */
    public static RepoChatTurnEvent questionAnswered(String id, boolean answered) {
        return of("question_answered", null, id, null, null, answered ? "answered" : "skipped");
    }

    public static RepoChatTurnEvent done(String stopReason) {
        return new RepoChatTurnEvent("done", null, null, null, null, null,
                stopReason == null ? "end_turn" : stopReason, null, null, null);
    }

    public static RepoChatTurnEvent error(String code, String message) {
        return new RepoChatTurnEvent("error", null, null, null, null, null, null, code,
                message == null ? "" : message, null);
    }

    private static RepoChatTurnEvent of(String type, String text, String id, String title, String kind, String status) {
        return new RepoChatTurnEvent(type, text, id, title, kind, status, null, null, null, null);
    }

    public boolean terminal() {
        return "done".equals(type) || "error".equals(type);
    }
}
