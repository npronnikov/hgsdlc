package ru.hgd.sdlc.adapters.persistence.useractivity;

import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;
import ru.hgd.sdlc.application.useractivity.model.UserActivityText;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Ячейки строки журнала в порядке колонок {@link #COLUMNS}: из них же подставляются значения в INSERT.
 * Поля обрезаются по колонкам здесь, а не в точке захвата: событие из топика может прийти длиннее.
 * Здесь же из каждого текста убираются знаки, которых база не хранит ({@link UserActivityText}):
 * общий путь для площадки, читателя топика и повтора выгрузки — иначе один такой знак отвергает
 * весь батч. Номер {@code seq} строка берёт из sequence базы.
 */
final class UserActivityRowCells {

    /** Колонки строки без {@code seq}: в порядке INSERT и чтения. */
    static final List<String> COLUMNS = List.of(
            "id", "occurred_at", "user_id", "username_snapshot", "event_type", "action",
            "entity_type", "entity_id", "entity_title_snapshot", "project_id", "result", "error_code",
            "ip", "user_agent", "http_method", "http_path", "request_id", "status_code", "on_behalf_of",
            "is_scheduled", "coalesce_count", "details_json", "session_id", "auth_method", "source_node",
            "error_message", "schema_version");

    private static final Set<String> IDENTIFIERS = Set.of("id", "project_id");

    private UserActivityRowCells() {
    }

    /** Строка контракта: значения ровно те, что уйдут в таблицу. */
    static Object[] of(UserActivityEvent event) {
        return new Object[]{
                event.id(), event.occurredAt().truncatedTo(ChronoUnit.MICROS),
                cell(event.userId(), 128), cell(event.usernameSnapshot(), 128), cell(event.eventType(), 64),
                cell(event.action(), 128), cell(event.entityType(), 64), cell(event.entityId(), 128),
                cell(event.entityTitle(), 255), event.projectId(), cell(event.result(), 16), cell(event.errorCode(), 128),
                cell(event.ip(), 64), cell(event.userAgent(), 512), cell(event.httpMethod(), 8), cell(event.httpPath(), 512),
                cell(event.requestId(), 64), event.statusCode(), cell(event.onBehalfOf(), 128), event.scheduled(),
                event.coalesceCount(), details(event.details()),
                cell(event.sessionId(), 64), cell(event.authMethod(), 16), cell(event.sourceNode(), 128),
                cell(event.errorMessage(), 500), event.schemaVersion()};
    }

    /** JSON details: без деталей — пустой объект (колонка не бывает пустой); escape нулевого знака jsonb не принимает. */
    static String details(java.util.Map<String, Object> details) {
        String json = UserActivityText.storable(UserActivityEventJson.writeDetails(details));
        return json == null ? "{}" : json.replace("\\u0000", "");
    }

    /** Текст колонки — обрезан по колонке и без знаков, которых база не хранит: обрезание могло оставить половину суррогатной пары. */
    static String cell(String value, int max) {
        return UserActivityText.storable(cut(value, max));
    }

    /** Подставляет ячейки строки; {@code jsonb} — база PostgreSQL: details уходят без типа, к jsonb их приводит оператор. */
    static void bind(PreparedStatement statement, Object[] cells, boolean jsonb) throws SQLException {
        for (int i = 0; i < cells.length; i++) {
            Object cell = cells[i];
            String column = COLUMNS.get(i);
            if (cell == null) {
                // PostgreSQL сверяет тип и у пустого значения: идентификатор — uuid, код ответа — integer
                statement.setObject(i + 1, null, IDENTIFIERS.contains(column) ? Types.OTHER
                        : "status_code".equals(column) ? Types.INTEGER : Types.VARCHAR);
            } else if (cell instanceof UUID uuid) {
                statement.setObject(i + 1, uuid, Types.OTHER);
            } else if (cell instanceof Instant instant) {
                statement.setObject(i + 1, OffsetDateTime.ofInstant(instant, ZoneOffset.UTC));
            } else if (cell instanceof Integer integer) {
                statement.setObject(i + 1, integer, Types.INTEGER);
            } else if (cell instanceof Boolean flag) {
                statement.setBoolean(i + 1, flag);
            } else {
                statement.setObject(i + 1, cell, jsonb && "details_json".equals(column) ? Types.OTHER : Types.VARCHAR);
            }
        }
    }

    private static String cut(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
