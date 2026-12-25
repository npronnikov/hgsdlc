package ru.hgd.sdlc.adapters.rest.useractivity;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Признак повтора идемпотентной команды. Его ставит на запрос идемпотентный совет контрольной плоскости,
 * когда на ключ команды уже есть сохранённый ответ; журнал только читает признак после ответа и базу
 * вокруг контроллера не читает. Прочие повторные обращения (ключ в теле, ход ассистента) признака не несут
 * и записываются как обычные запросы.
 */
public final class ActivityReplays {

    /** Имя атрибута — как у идемпотентного совета: контрольная плоскость зависит от журнала, не наоборот. */
    private static final String REPLAYED = "ru.hgd.sdlc.adapters.rest.idempotency.IdempotencyInterceptor.replayed";

    private ActivityReplays() {
    }

    /** Запрос с этим ключом уже выполнен: контроллер вернул сохранённый ответ. */
    public static boolean recognized(HttpServletRequest request) {
        return request.getAttribute(REPLAYED) == Boolean.TRUE;
    }
}
