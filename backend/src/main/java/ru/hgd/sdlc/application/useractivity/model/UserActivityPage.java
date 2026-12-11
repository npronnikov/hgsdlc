package ru.hgd.sdlc.application.useractivity.model;

import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;

import java.util.List;

/** Страница журнала: события и курсор следующей страницы ({@code null} на последней). */
public record UserActivityPage(
        List<UserActivityEventEntity> items,
        String nextCursor
) {
}
