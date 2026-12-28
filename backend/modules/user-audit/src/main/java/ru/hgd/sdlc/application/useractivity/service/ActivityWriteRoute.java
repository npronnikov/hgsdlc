package ru.hgd.sdlc.application.useractivity.service;

import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

/**
 * Когда событие ставится в очередь писателя. Журнал никогда не пишется в транзакции бизнес-операции:
 * писатель записывает каждое событие отдельной транзакцией — отказ журнала не касается операции.
 */
public enum ActivityWriteRoute {
    /** После коммита бизнес-операции; без транзакции — сразу в очередь. */
    AFTER_COMMIT,
    /** Сразу, не дожидаясь коммита: событие обязано пережить откат операции. */
    IMMEDIATE;

    public static ActivityWriteRoute route(UserActivityType type) {
        // чтение (просмотры) ничего не меняет — ждать коммита нечего
        return type.category() == ActivityCategory.USER_VIEW ? IMMEDIATE : AFTER_COMMIT;
    }
}
