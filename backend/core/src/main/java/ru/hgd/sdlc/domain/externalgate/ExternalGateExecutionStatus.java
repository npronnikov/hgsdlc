package ru.hgd.sdlc.domain.externalgate;

/**
 * Жизненный цикл одной попытки внешнего гейта. Попытка = одна node_execution:
 * повторный заход цикла on_rework создаёт новую node_execution и новый execution.
 */
public enum ExternalGateExecutionStatus {
    /** Создан, ждёт dispatch worker (next_dispatch_at откладывает безопасный retry). */
    DISPATCH_PENDING,
    /** Попытка отправки зафиксирована до HTTP POST; после рестарта доставка неизвестна. */
    DISPATCHING,
    /** Trigger принят внешней системой, ждём observation (poll или callback). */
    WAITING,
    /** Terminal observation получен, собираем evidence и summary. */
    RESOLVING,
    /** Терминальный результат и маршрут сохранены; переход Flow может ещё выполняться. */
    RESOLVED,
    /** Trigger отправлен, но ответ потерян (обрыв после body): авто-retry запрещён. */
    DELIVERY_UNKNOWN,
    /** Deadline истёк до terminal result; применён on_timeout. */
    TIMED_OUT,
    /** Техническая ошибка (auth, malformed, секрет недоступен); implicit failure. */
    FAILED,
    /** Run отменён; Flow не возобновляется. */
    CANCELLED
}
