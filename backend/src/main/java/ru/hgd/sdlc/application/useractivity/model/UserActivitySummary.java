package ru.hgd.sdlc.application.useractivity.model;

import java.util.List;

/** Сводка для карточек страницы, включая состояние типов ({@code categories}). */
public record UserActivitySummary(
        long total24h,
        long failedLogins24h,
        long scheduled24h,
        List<String> disabledCategories,
        /** События, которые хранилище не приняло с первого раза; большинство дописывается повтором. */
        long failedWrites,
        /** События, потерянные с момента запуска: повторить их уже некуда. */
        long lostWrites,
        /** События, которые ждут хранилища прямо сейчас: запись в них отстаёт. */
        long pendingWrites,
        List<CategorySettings> categories
) {
}
