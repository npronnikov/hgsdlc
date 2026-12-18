package ru.hgd.sdlc.domain.shared;

/**
 * Объект существует, но принадлежит другой команде. Ответ клиенту — как для отсутствующего
 * объекта (не раскрывает существование), а журнал действий пишет отказ в доступе.
 */
public class ForeignObjectDeniedException extends NotFoundException {

    public ForeignObjectDeniedException(String message) {
        super(message);
    }
}
