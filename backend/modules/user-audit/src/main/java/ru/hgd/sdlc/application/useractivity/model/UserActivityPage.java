package ru.hgd.sdlc.application.useractivity.model;

import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;

import java.util.List;

/**
 * Страница журнала. Постраничное листание называет номер и размер страницы и общее число строк
 * выборки; листание по курсору — только курсор следующей страницы ({@code null} на последней).
 * {@code masked} — строки отданы без контекста и данных: их видит только аудитор.
 */
public record UserActivityPage(
        List<UserActivityEventEntity> items,
        String nextCursor,
        Long total,
        Integer page,
        Integer size,
        boolean masked
) {
    public UserActivityPage(List<UserActivityEventEntity> items, String nextCursor) {
        this(items, nextCursor, null, null, null, false);
    }

    public UserActivityPage(List<UserActivityEventEntity> items, String nextCursor, Long total, Integer page, Integer size) {
        this(items, nextCursor, total, page, size, false);
    }
}
