package ru.hgd.sdlc.application.useractivity.model;

import java.util.List;

/**
 * Сводка для карточек страницы, включая состояние типов ({@code categories}).
 * <p>
 * Когда журнал не читается, сводка всё равно есть: {@code countsAvailable = false}, счётчики за сутки
 * и выключенные категории неизвестны ({@code null}; в REST эти поля отсутствуют), список типов пуст,
 * а состояние доставки — из памяти писателя: страница показывает, сколько событий ждёт хранилища.
 */
public record UserActivitySummary(
        /** false — журнал не прочитан: счётчики за сутки неизвестны. */
        boolean countsAvailable,
        Long total24h,
        Long failedLogins24h,
        List<String> disabledCategories,
        /** События, которые хранилище не приняло с первого раза; большинство дописывается повтором. */
        long failedWrites,
        /** События, потерянные с момента запуска: повторить их уже некуда. */
        long lostWrites,
        /** События, не дошедшие до очереди с момента запуска: собрать событие не удалось. */
        long droppedWrites,
        /** События, которые ждут хранилища прямо сейчас: запись в них отстаёт. */
        long pendingWrites,
        List<CategorySettings> categories
) {
}
