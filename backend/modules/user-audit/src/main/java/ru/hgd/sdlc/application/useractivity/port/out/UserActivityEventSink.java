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
     * Записывает батч всегда своей транзакцией: событие переживает откат транзакции вызывающего
     * (неудачный вход) и не зависит от её коммита. Журнал никогда не присоединяется к транзакции
     * бизнес-операции. Повтор записи того же события не создаёт второй строки.
     */
    void append(List<UserActivityEvent> events);

    /**
     * Хранилище отвергло содержимое батча, а не отказало в обслуживании: тот же батч будет отвергнут
     * и при повторе — знак, который база не хранит, значение вне ограничений таблицы. Такой отказ
     * не говорит о недоступности хранилища, зато повторять его бессмысленно: писатель делит батч,
     * чтобы одно событие не блокировало остальные.
     */
    class RejectedBatchException extends IllegalStateException {

        public RejectedBatchException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
