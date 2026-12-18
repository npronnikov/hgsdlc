package ru.hgd.sdlc.application.useractivity.port.out;

import ru.hgd.sdlc.application.useractivity.model.UserActivityIntegrityReport;

/**
 * Целостность строк журнала в хранилище: сверка цепочки строк с их содержимым. Есть только у
 * хранилища, которое держит цепочку (таблица базы); запись в топик цепочки не образует.
 */
public interface UserActivityIntegrityPort {

    /** Сверяет цепочку; исключение означает, что хранилище недоступно, а не что цепочка нарушена. */
    UserActivityIntegrityReport verify();
}
