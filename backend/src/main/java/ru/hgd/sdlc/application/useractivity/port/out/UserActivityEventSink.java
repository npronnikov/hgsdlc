package ru.hgd.sdlc.application.useractivity.port.out;

import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;

import java.util.List;

/**
 * Куда уходят события журнала. Реализации — адаптеры хранилищ: запись в таблицу, запись в Kafka.
 * Потребитель топика кладёт прочитанные события в базу тем же адаптером записи в базу, поэтому
 * аудит потом выносится в отдельный сервис без смены формата.
 */
public interface UserActivityEventSink {

    /**
     * Записывает батч так, чтобы он пережил всё, что происходит в транзакции вызывающего:
     * её откат (неудачный вход) или уже случившийся коммит (изменение после ответа).
     * Повтор записи того же события не создаёт второй строки.
     */
    void append(List<UserActivityEvent> events);

    /**
     * Записывает батч в транзакции вызывающего, если она есть: доказательное событие и
     * бизнес-операция коммитятся вместе либо никак. Вызывается только у адаптеров,
     * вернувших true в {@link #joinsTransaction()}; остальные пишут как обычно.
     */
    default void appendInCallerTransaction(List<UserActivityEvent> events) {
        append(events);
    }

    /**
     * Может ли адаптер записать событие в транзакции бизнес-операции. База — да; транспорт,
     * который не разделяет транзакцию (Kafka), — нет, и такие события уходят после коммита.
     */
    default boolean joinsTransaction() {
        return false;
    }
}
