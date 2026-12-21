package ru.hgd.sdlc.adapters.persistence.useractivity;

import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;
import ru.hgd.sdlc.application.useractivity.model.UserActivityText;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Ячейки строки журнала в порядке колонок, из которых считается хеш: из них же подставляются
 * значения в INSERT и из них же собирается канонический текст при проверке. Запись и проверка
 * видят строку одинаково — иначе хеш одной и той же строки сошёлся бы только на одном конце.
 * Поля обрезаются по колонкам здесь, а не в точке захвата: событие из топика может прийти длиннее.
 * Здесь же из каждого текста убираются знаки, которых база не хранит ({@link UserActivityText}):
 * общий путь для площадки, читателя топика и повтора выгрузки — иначе один такой знак отвергает
 * весь батч.
 * <p>
 * Запись режет строку по {@link UserActivityRowLayout#CURRENT}; сверка читает колонки всех
 * известных раскладок и для каждой строки берёт колонки её версии — см. {@link UserActivityRowLayout}.
 */
final class UserActivityRowCells {

    /** Колонки INSERT — в порядке {@link UserActivityRowLayout#CURRENT}, за ними хеши цепочки. */
    static final String[] HASHED_COLUMNS = UserActivityRowLayout.CURRENT.columns().toArray(new String[0]);
    /** Колонки, которые читает сверка: все колонки известных раскладок. */
    static final List<String> READ_COLUMNS = UserActivityRowLayout.columnsOf(UserActivityRowLayout.BUILT_IN);
    private static final int SCHEMA_VERSION_COLUMN = READ_COLUMNS.indexOf("schema_version");

    private UserActivityRowCells() {
    }

    /** Строка контракта с присвоенным номером: значения ровно те, что уйдут в таблицу. */
    static Object[] of(UserActivityEvent event, long seq) {
        return new Object[]{
                seq, event.id(), event.occurredAt().truncatedTo(ChronoUnit.MICROS),
                cell(event.userId(), 128), cell(event.usernameSnapshot(), 128), cell(event.eventType(), 64),
                cell(event.action(), 128), cell(event.entityType(), 64), cell(event.entityId(), 128),
                cell(event.entityTitle(), 255), event.projectId(), cell(event.result(), 16), cell(event.errorCode(), 128),
                cell(event.ip(), 64), cell(event.userAgent(), 512), cell(event.httpMethod(), 8), cell(event.httpPath(), 512),
                cell(event.requestId(), 64), event.statusCode(), cell(event.onBehalfOf(), 128), event.scheduled(),
                event.coalesceCount(), UserActivityText.storable(UserActivityEventJson.writeDetails(event.details())),
                cell(event.sessionId(), 64), cell(event.authMethod(), 16), cell(event.sourceNode(), 128),
                cell(event.errorMessage(), 500), event.schemaVersion()};
    }

    /** Текст колонки — обрезан по колонке и без знаков, которых база не хранит: обрезание могло оставить половину суррогатной пары. */
    private static String cell(String value, int max) {
        return UserActivityText.storable(cut(value, max));
    }

    /** Текст ячеек строки, прочитанной из базы, — в порядке {@link #READ_COLUMNS}. */
    static List<String> texts(ResultSet row) throws SQLException {
        List<String> texts = new ArrayList<>(READ_COLUMNS.size());
        for (String column : READ_COLUMNS) {
            switch (column) {
                case "id", "project_id" -> texts.add(identifier(row.getObject(column)));
                case "occurred_at" -> texts.add(text(row.getObject(column, OffsetDateTime.class).toInstant()));
                // PostgreSQL отдаёт булево значение как t/f, H2 — как TRUE/FALSE: приводим к одному виду
                case "is_scheduled" -> texts.add(Boolean.toString(row.getBoolean(column)));
                default -> texts.add(text(row.getString(column)));
            }
        }
        return texts;
    }

    static List<String> texts(Object[] cells) {
        List<String> texts = new ArrayList<>(cells.length);
        for (Object cell : cells) {
            texts.add(text(cell));
        }
        return texts;
    }

    /** Версия схемы строки, прочитанной из базы: колонка непустая, число в ней всегда целое. */
    static int schemaVersion(List<String> texts) {
        return Integer.parseInt(texts.get(SCHEMA_VERSION_COLUMN));
    }

    /** Значение ячейки текстом: null — отсутствие значения, момент — с точностью базы, остальное — как есть. */
    private static String text(Object cell) {
        if (cell == null) {
            return null;
        }
        if (cell instanceof Instant instant) {
            return UserActivityRowHash.instant(instant);
        }
        if (cell instanceof OffsetDateTime time) {
            return UserActivityRowHash.instant(time.toInstant());
        }
        return String.valueOf(cell);
    }

    /** Идентификатор из базы: драйверы отдают его объектом UUID, но байтовый вид тоже приводим к канонической записи. */
    private static String identifier(Object value) throws SQLException {
        if (value == null) {
            return null;
        }
        if (value instanceof byte[] bytes) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            return new UUID(buffer.getLong(), buffer.getLong()).toString();
        }
        return value.toString();
    }

    /** Подставляет ячейки, а за ними хеш предыдущей строки и хеш самой строки. */
    static void bind(PreparedStatement statement, Object[] cells, String prevHash, String rowHash) throws SQLException {
        int index = 1;
        for (int i = 0; i < cells.length; i++) {
            Object cell = cells[i];
            String column = HASHED_COLUMNS[i];
            if (cell == null) {
                // PostgreSQL сверяет тип и у пустого значения: идентификатор — uuid, код ответа — integer
                statement.setObject(index++, null, IDENTIFIERS.contains(column) ? Types.OTHER
                        : "status_code".equals(column) ? Types.INTEGER : Types.VARCHAR);
            } else if (cell instanceof UUID uuid) {
                statement.setObject(index++, uuid, Types.OTHER);
            } else if (cell instanceof Instant instant) {
                statement.setObject(index++, OffsetDateTime.ofInstant(instant, ZoneOffset.UTC));
            } else if (cell instanceof Integer integer) {
                statement.setObject(index++, integer, Types.INTEGER);
            } else if (cell instanceof Boolean flag) {
                statement.setBoolean(index++, flag);
            } else if (cell instanceof Long number) {
                statement.setLong(index++, number);
            } else {
                statement.setString(index++, (String) cell);
            }
        }
        statement.setString(index++, prevHash);
        statement.setString(index, rowHash);
    }

    private static final java.util.Set<String> IDENTIFIERS = java.util.Set.of("id", "project_id");

    private static String cut(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
