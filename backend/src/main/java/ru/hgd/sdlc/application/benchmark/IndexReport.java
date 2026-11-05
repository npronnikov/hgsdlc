package ru.hgd.sdlc.application.benchmark;

import java.util.List;
import java.util.Map;

/**
 * Отчёт переиндексации каталога задач (O03): достоверный статус и счётчики
 * вместо молчаливого пропуска битых задач. {@code errors} — safe-проекции
 * (taskKey + code + message [+ violations]); абсолютные пути и сырые сообщения
 * драйверов не раскрываются. Задачи, сохранённые из-за исторических клеток,
 * отчётом как валидные не объявляются (в indexed не входят).
 */
public record IndexReport(
        String status,
        int scanned,
        int indexed,
        int skipped,
        List<IndexError> errors
) {

    public static final String STATUS_COMPLETED = "completed";
    public static final String STATUS_COMPLETED_WITH_ERRORS = "completed_with_errors";
    public static final String STATUS_FAILED = "failed";

    /**
     * status: пустой каталог или только валидные задачи — completed; есть и
     * проиндексированные, и битые — completed_with_errors; ни одна задача не
     * прошла — failed (при наличии кандидатов).
     */
    public static IndexReport of(int scanned, int indexed, List<IndexError> errors) {
        List<IndexError> safeErrors = errors == null ? List.of() : List.copyOf(errors);
        String status;
        if (safeErrors.isEmpty()) {
            status = STATUS_COMPLETED;
        } else if (indexed > 0) {
            status = STATUS_COMPLETED_WITH_ERRORS;
        } else {
            status = STATUS_FAILED;
        }
        return new IndexReport(status, scanned, indexed, safeErrors.size(), safeErrors);
    }

    public record IndexError(
            String taskKey,
            String code,
            String message,
            List<Map<String, Object>> violations
    ) {
    }
}
