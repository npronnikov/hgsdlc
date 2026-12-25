package ru.hgd.sdlc.application.useractivity.service;

import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;

import java.util.ArrayList;
import java.util.List;

/** Факт записи события — то, что видит администратор без роли аудитора; контекст и данные остаются аудитору. */
public final class UserActivityFacts {

    /** Столбцы, которые читатель факта выбирает из хранилища; {@code seq} — навигация курсора, наружу не отдаётся. */
    public static final List<String> COLUMNS = List.of(
            "seq", "occurred_at", "event_type", "action", "result", "status_code");

    /** Поля факта наружу (ответ и файл): столбцы факта без номера строки, с категорией за типом события. */
    public static final List<String> FIELDS = fields();

    private UserActivityFacts() {
    }

    private static List<String> fields() {
        List<String> fields = new ArrayList<>();
        for (String column : COLUMNS) {
            if ("seq".equals(column)) {
                continue;
            }
            fields.add(column);
            if ("event_type".equals(column)) {
                fields.add("category");
            }
        }
        return List.copyOf(fields);
    }

    /** Копия события без контекста и данных; заполняются только столбцы из {@link #COLUMNS}. */
    public static UserActivityEventEntity of(UserActivityEventEntity event) {
        UserActivityEventEntity.UserActivityEventEntityBuilder fact = UserActivityEventEntity.builder();
        for (String column : COLUMNS) {
            switch (column) {
                case "seq" -> fact.seq(event.getSeq());
                case "occurred_at" -> fact.occurredAt(event.getOccurredAt());
                case "event_type" -> fact.eventType(event.getEventType());
                case "action" -> fact.action(event.getAction());
                case "result" -> fact.result(event.getResult());
                case "status_code" -> fact.statusCode(event.getStatusCode());
                default -> throw new IllegalStateException("No reader for fact column " + column);
            }
        }
        return fact.build();
    }

    /** Необязательная способность хранилища журнала: выбрать читателю факта сразу только столбцы факта. */
    public interface ColumnReader {

        /** Строки факта, новые сверху — то же окно, что у {@code findEvents(filter, offset, limit)} с нулевым смещением. */
        default List<UserActivityEventEntity> findFacts(UserActivityEventFilter filter, int limit) {
            return findFacts(filter, 0, limit);
        }

        /** Окно строк факта — то же, что у {@code findEvents(filter, offset, limit)}. */
        List<UserActivityEventEntity> findFacts(UserActivityEventFilter filter, int offset, int limit);

        /** Строка факта по номеру строки журнала — карточка читателю без контекста; null — строки нет. */
        UserActivityEventEntity findFactBySeq(long seq);
    }
}
