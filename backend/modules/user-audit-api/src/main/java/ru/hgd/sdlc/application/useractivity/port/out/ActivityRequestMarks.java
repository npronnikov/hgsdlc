package ru.hgd.sdlc.application.useractivity.port.out;

/**
 * Признаки на запросе, которые ставят другие модули, а журнал действий только читает после ответа.
 */
public final class ActivityRequestMarks {

    /** Идемпотентная команда этого запроса — повтор: совет идемпотентности контрольной плоскости вернул сохранённый ответ. */
    public static final String REPLAYED = "ru.hgd.sdlc.adapters.rest.idempotency.IdempotencyInterceptor.replayed";

    private ActivityRequestMarks() {
    }
}
