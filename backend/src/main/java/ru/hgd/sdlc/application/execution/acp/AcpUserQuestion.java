package ru.hgd.sdlc.application.execution.acp;

import java.util.List;

/**
 * Вопрос агента к пользователю (инструмент ask_user_question), пришедший по ACP как запрос
 * разрешения с {@code _meta.qwenInteractionKind = "user_question"}.
 *
 * @param toolCallId идентификатор вызова инструмента агентом
 * @param questions 1–4 вопроса; ответ на каждый — строка по индексу вопроса ("0", "1", …)
 */
public record AcpUserQuestion(String toolCallId, List<Question> questions) {

    public AcpUserQuestion {
        questions = questions == null ? List.of() : List.copyOf(questions);
    }

    public record Question(String header, String question, boolean multiSelect, List<Option> options) {
        public Question {
            options = options == null ? List.of() : List.copyOf(options);
        }
    }

    public record Option(String label, String description) {
    }
}
