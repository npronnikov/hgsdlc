package ru.hgd.sdlc.application.useractivity.service;

import ru.hgd.sdlc.domain.useractivity.UserActivityType;

/**
 * Маршрут записи события — чем событие доказательнее, тем строже гарантия.
 */
public enum ActivityWriteRoute {
    /**
     * В той же транзакции, что и бизнес-операция: коммитятся вместе либо никак. Когда хранилище
     * не разделяет транзакцию (Kafka), событие уходит после коммита, как изменение.
     */
    SAME_TRANSACTION,
    /** Синхронно и независимо от транзакции бизнес-операции: переживает её откат (неудачный вход). */
    NEW_TRANSACTION,
    /** После коммита бизнес-операции, через очередь; отказ хранилища виден счётчиком на странице. */
    AFTER_COMMIT,
    /** Асинхронно, с допустимыми потерями (просмотры). */
    BEST_EFFORT;

    public static ActivityWriteRoute route(UserActivityType type) {
        return switch (type.category()) {
            case AUTH, SECRET_VIEW, ADMIN, EXPORT, API_KEY_USED -> SAME_TRANSACTION;
            case USER_MUTATION, SCHEDULER_MUTATION, ASSISTANT, SYSTEM -> AFTER_COMMIT;
            case USER_VIEW -> BEST_EFFORT;
        };
    }
}
