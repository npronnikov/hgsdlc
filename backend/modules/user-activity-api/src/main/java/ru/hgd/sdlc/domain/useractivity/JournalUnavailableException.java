package ru.hgd.sdlc.domain.useractivity;

/**
 * Журнал действий недоступен: не принял доказательное событие, а операция без него не выполняется,
 * либо не отвечает на чтение — список, выгрузка и сверка не могут вернуть данные.
 * Текст для пользователя — общий: причина с текстом ошибки хранилища остаётся в журнале приложения.
 */
public class JournalUnavailableException extends RuntimeException {

    public static final String ERROR_CODE = "audit_journal_unavailable";
    public static final String MESSAGE =
            "The operation is rejected: the activity journal is unavailable and cannot record it. Try again later.";
    public static final String READ_MESSAGE =
            "The activity journal is unavailable and cannot be read. Try again later.";

    public JournalUnavailableException() {
        super(MESSAGE);
    }

    /** {@code cause} — ошибка хранилища; в ответ клиенту не попадает, остаётся в журнале приложения. */
    public JournalUnavailableException(Throwable cause) {
        super(MESSAGE, cause);
    }

    /** Чтение журнала: {@code message} — общий текст отказа, {@code cause} — ошибка хранилища. */
    public JournalUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
