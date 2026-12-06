package ru.hgd.sdlc.domain.repochat;

/** Жизненный цикл рабочей копии чата: клонирование → готов, либо ошибка; CLOSED — копия удалена очисткой. */
public enum RepoChatStatus {
    PREPARING,
    READY,
    FAILED,
    CLOSED
}
