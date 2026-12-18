package ru.hgd.sdlc.application.useractivity.port.out;

import ru.hgd.sdlc.application.useractivity.model.ActivityActor;
import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;

import java.util.Optional;

/**
 * Контекст текущего HTTP-запроса. Реализация живёт в REST-слое: прикладной слой
 * не работает с servlet API и SecurityContext напрямую.
 */
public interface ActivityRequestContextPort {

    Optional<ActivityRequestContext> current();

    /** Актёр текущего запроса — для точек захвата, которым актёр не передан явно. */
    Optional<ActivityActor> currentActor();

    /**
     * Текущий запрос повторил уже исполненную команду и получил сохранённый ответ: нового действия
     * в нём нет, и журнал не записывает его второй раз.
     */
    void markReplayed();

    /**
     * Неудачный исход этого запроса уже записан службой, которой он известен (код и текст при ней):
     * перехватчик не пишет его второй раз.
     */
    void markFailureRecorded();

    /**
     * Запрос ответит успехом, но ничего не изменил — например, отмена уже завершённого запуска.
     * Журнал записывает такое действие как неудачу с этим кодом и текстом ошибки.
     */
    void markNoEffect(String errorCode, String errorMessage);
}
