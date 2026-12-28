package ru.hgd.sdlc.domain.useractivity;

/**
 * Журнал действий не отвечает на чтение: список, выгрузка и сверка не могут вернуть данные.
 * На запись исключения нет: события уходят в очередь писателя, который пишет отдельной транзакцией
 * и повторяет запись, пока хранилище не примет, — отказ журнала не касается бизнес-операции.
 * Текст для пользователя — общий: причина с текстом ошибки хранилища остаётся в журнале приложения.
 */
public class JournalUnavailableException extends RuntimeException {

    public static final String ERROR_CODE = "audit_journal_unavailable";
    public static final String READ_MESSAGE =
            "The activity journal is unavailable and cannot be read. Try again later.";

    /** {@code message} — общий текст отказа, {@code cause} — ошибка хранилища. */
    public JournalUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
