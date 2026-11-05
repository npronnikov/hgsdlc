package ru.hgd.sdlc.application.execution.result;

import ru.hgd.sdlc.domain.execution.RunScheduleEntity;

/**
 * Исход ручного trigger: обновлённая строка расписания + достоверный результат
 * попытки создания run (O01). HTTP 2xx означает доставленный result, не launch.
 */
public record ScheduleTriggerOutcome(RunScheduleEntity schedule, ScheduleLaunchOutcome result) {
}
