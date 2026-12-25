package ru.hgd.sdlc.application.useractivity.port.out;

import ru.hgd.sdlc.application.useractivity.model.ActivityActor;
import ru.hgd.sdlc.application.useractivity.model.ActivityRequestContext;

import java.util.Map;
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
     * Подробности действия, которые известны только службе: идентификатор созданного запуска, расписание,
     * исход применённого шага. Перехватчик журнала соединяет их с деталями события, которое запишет
     * по этому запросу; одноимённые ключи позднейшего вызова заменяют прежние. Вне запроса — без последствий.
     */
    void addDetails(Map<String, Object> details);
}
