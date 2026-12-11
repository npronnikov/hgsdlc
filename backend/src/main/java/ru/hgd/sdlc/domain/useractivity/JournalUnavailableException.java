package ru.hgd.sdlc.domain.useractivity;

/**
 * Журнал действий не принял доказательное событие, а операция без него не выполняется.
 * Текст для пользователя — общий: причина с текстом ошибки хранилища остаётся в журнале приложения.
 */
public class JournalUnavailableException extends RuntimeException {

    public static final String ERROR_CODE = "audit_journal_unavailable";
    public static final String MESSAGE =
            "The operation is rejected: the activity journal is unavailable and cannot record it. Try again later.";

    public JournalUnavailableException() {
        super(MESSAGE);
    }
}
