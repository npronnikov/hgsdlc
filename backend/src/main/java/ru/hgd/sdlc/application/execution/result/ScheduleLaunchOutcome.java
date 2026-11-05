package ru.hgd.sdlc.application.execution.result;

import java.util.UUID;

/**
 * Результат одной попытки запуска расписания (O01): достоверный исход
 * createRun без ложного success. {@code created=true} означает закоммиченный
 * run (не завершение исполнения); при отказе хранится только безопасная
 * публичная проекция (code + safe message/violations).
 */
public record ScheduleLaunchOutcome(
        boolean created,
        UUID runId,
        String runStatus,
        String errorCode,
        String errorJson
) {
    public static ScheduleLaunchOutcome created(UUID runId, String runStatus) {
        return new ScheduleLaunchOutcome(true, runId, runStatus, null, null);
    }

    public static ScheduleLaunchOutcome failed(String errorCode, String errorJson) {
        return new ScheduleLaunchOutcome(false, null, null, errorCode, errorJson);
    }
}
