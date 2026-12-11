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
}
