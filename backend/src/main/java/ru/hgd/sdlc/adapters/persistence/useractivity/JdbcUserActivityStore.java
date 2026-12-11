package ru.hgd.sdlc.adapters.persistence.useractivity;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * Адаптер записи событий журнала в базу. Работает с контрактом события, а не со строкой JPA:
 * тот же код кладёт в таблицу события площадки и события, прочитанные из Kafka.
 * <p>
 * Вставка идемпотентна по идентификатору ({@code ON CONFLICT DO NOTHING}): повторная доставка
 * сообщения не создаёт второй строки и не меняет существующую — журнал остаётся append-only.
 * Номер {@code seq} присваивает база при вставке, поэтому опоздавшие события упорядочены
 * по времени записи, а их собственное время остаётся в {@code occurred_at}.
 * <p>
 * Два режима записи. {@link #append} всегда пишет своей транзакцией: событие переживает откат
 * транзакции вызывающего (неудачный вход) и уже случившийся коммит (изменение после ответа).
 * {@link #appendInCallerTransaction} присоединяется к транзакции бизнес-операции, когда
 * доказательное событие должно закоммититься вместе с ней — либо никак.
 */
public class JdbcUserActivityStore implements UserActivityEventSink {

    static final String INSERT_SQL = """
            INSERT INTO user_activity_events (
                id, occurred_at, user_id, username_snapshot, event_type, action,
                entity_type, entity_id, entity_title_snapshot, project_id, result, error_code,
                ip, user_agent, http_method, http_path, request_id, status_code,
                on_behalf_of, is_scheduled, coalesce_count, details_json,
                session_id, auth_method, source_node, error_message)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT DO NOTHING
            """;

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate ownTransaction;
    private final TransactionTemplate callerTransaction;

    public JdbcUserActivityStore(JdbcTemplate jdbcTemplate, PlatformTransactionManager transactionManager) {
        this.jdbcTemplate = jdbcTemplate;
        this.ownTransaction = new TransactionTemplate(transactionManager);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.callerTransaction = new TransactionTemplate(transactionManager);
    }

    @Override
    public boolean joinsTransaction() {
        return true;
    }

    @Override
    public void append(List<UserActivityEvent> events) {
        if (events == null || events.isEmpty()) {
            return;
        }
        ownTransaction.executeWithoutResult(status -> insert(events));
    }

    @Override
    public void appendInCallerTransaction(List<UserActivityEvent> events) {
        if (events == null || events.isEmpty()) {
            return;
        }
        callerTransaction.executeWithoutResult(status -> insert(events));
    }

    private void insert(List<UserActivityEvent> events) {
        try {
            jdbcTemplate.batchUpdate(INSERT_SQL, new BatchPreparedStatementSetter() {
                @Override
                public void setValues(PreparedStatement statement, int index) throws SQLException {
                    bind(statement, events.get(index));
                }

                @Override
                public int getBatchSize() {
                    return events.size();
                }
            });
        } catch (DataAccessException storeFailure) {
            // за первой строкой текста причины база приводит текст команды INSERT: он попадёт
            // в отчёт о доставке, а оттуда — в журнал, который читают и выгружают
            throw new IllegalStateException("User activity store rejected the batch: "
                    + firstLine(storeFailure.getMostSpecificCause().getMessage()), storeFailure);
        }
    }

    private static void bind(PreparedStatement statement, UserActivityEvent event) throws SQLException {
        int i = 1;
        statement.setObject(i++, event.id(), Types.OTHER);
        statement.setObject(i++, OffsetDateTime.ofInstant(event.occurredAt(), ZoneOffset.UTC));
        statement.setString(i++, cut(event.userId(), 128));
        statement.setString(i++, cut(event.usernameSnapshot(), 128));
        statement.setString(i++, cut(event.eventType(), 64));
        statement.setString(i++, cut(event.action(), 128));
        statement.setString(i++, cut(event.entityType(), 64));
        statement.setString(i++, cut(event.entityId(), 128));
        statement.setString(i++, cut(event.entityTitle(), 255));
        statement.setObject(i++, event.projectId(), Types.OTHER);
        statement.setString(i++, cut(event.result(), 16));
        statement.setString(i++, cut(event.errorCode(), 128));
        statement.setString(i++, cut(event.ip(), 64));
        statement.setString(i++, cut(event.userAgent(), 512));
        statement.setString(i++, cut(event.httpMethod(), 8));
        statement.setString(i++, cut(event.httpPath(), 512));
        statement.setString(i++, cut(event.requestId(), 64));
        statement.setObject(i++, event.statusCode(), Types.INTEGER);
        statement.setString(i++, cut(event.onBehalfOf(), 128));
        statement.setBoolean(i++, event.scheduled());
        statement.setInt(i++, event.coalesceCount());
        statement.setString(i++, UserActivityEventJson.writeDetails(event.details()));
        statement.setString(i++, cut(event.sessionId(), 64));
        statement.setString(i++, cut(event.authMethod(), 16));
        statement.setString(i++, cut(event.sourceNode(), 128));
        statement.setString(i, cut(event.errorMessage(), 500));
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "";
        }
        int lineEnd = message.indexOf('\n');
        return (lineEnd < 0 ? message : message.substring(0, lineEnd)).replaceAll(";\\s*SQL statement:?", "");
    }

    /** Площадка обрезает поля ещё в точке захвата; событие из топика может прийти длиннее колонки. */
    private static String cut(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
