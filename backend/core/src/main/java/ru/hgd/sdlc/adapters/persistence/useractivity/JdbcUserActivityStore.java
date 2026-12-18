package ru.hgd.sdlc.adapters.persistence.useractivity;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Адаптер записи событий журнала в базу. Работает с контрактом события, а не со строкой JPA:
 * тот же код кладёт в таблицу события площадки и события, прочитанные из Kafka.
 * <p>
 * Вставка идемпотентна по идентификатору ({@code ON CONFLICT (id) DO NOTHING}): повторная доставка
 * сообщения не создаёт второй строки и не меняет существующую — журнал остаётся append-only.
 * Идентификатор, повторённый в одном батче или уже лежащий в таблице, отбрасывается до хеширования,
 * под блокировкой головы: пропущенная строка не входит в цепочку и не двигает голову, а конфликт
 * по другому ограничению не проходит бесследно — батч не записан целиком.
 * Номер {@code seq} строка получает из sequence под блокировкой головы цепочки, поэтому номера
 * записанных строк идут в порядке цепочки, а опоздавшие события упорядочены по времени записи;
 * их собственное время остаётся в {@code occurred_at}.
 * <p>
 * Каждая строка входит в цепочку: {@code row_hash} считается от содержимого строки и
 * {@code prev_hash} — хеша предыдущей записанной строки. Запись идёт под блокировкой головы,
 * взятой в транзакции вставки, — цепочка не раздваивается между экземплярами. Строки, которые
 * уже лежат в таблице (повторная доставка), в цепочку второй раз не входят.
 * <p>
 * Два режима записи. {@link #append} всегда пишет своей транзакцией: событие переживает откат
 * транзакции вызывающего (неудачный вход) и уже случившийся коммит (изменение после ответа).
 * {@link #appendInCallerTransaction} присоединяется к транзакции бизнес-операции, когда
 * доказательное событие должно закоммититься вместе с ней — либо никак.
 */
public class JdbcUserActivityStore implements UserActivityEventSink {

    /**
     * Колонки — в порядке {@link UserActivityRowCells#HASHED_COLUMNS}, за ними хеши цепочки;
     * цель конфликта подставляется по базе ({@link #insertSql()}).
     */
    static final String INSERT_SQL = """
            INSERT INTO user_activity_events (
                seq, id, occurred_at, user_id, username_snapshot, event_type, action,
                entity_type, entity_id, entity_title_snapshot, project_id, result, error_code,
                ip, user_agent, http_method, http_path, request_id, status_code,
                on_behalf_of, is_scheduled, coalesce_count, details_json,
                session_id, auth_method, source_node, error_message, schema_version, prev_hash, row_hash)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            %s
            """;
    /** Идемпотентность — по идентификатору: конфликт по другому ограничению не пропускается молча. */
    private static final String CONFLICT_BY_ID = "ON CONFLICT (id) DO NOTHING";
    /** H2 цели конфликта не разбирает: там пропущенная строка видна по числу вставленных. */
    private static final String CONFLICT_ANY = "ON CONFLICT DO NOTHING";

    private final JdbcTemplate jdbcTemplate;
    private final JdbcUserActivityChain chain;
    private final TransactionTemplate ownTransaction;
    private final TransactionTemplate callerTransaction;
    private volatile String insertSql;

    public JdbcUserActivityStore(JdbcTemplate jdbcTemplate, PlatformTransactionManager transactionManager,
                                 JdbcUserActivityChain chain) {
        this.jdbcTemplate = jdbcTemplate;
        this.chain = chain;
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
            String prev = chain.lockHead().lastHash();
            List<UserActivityEvent> fresh = freshEvents(events);
            if (fresh.isEmpty()) {
                return;
            }
            List<Long> seqs = chain.nextSeqs(fresh.size());
            List<Object[]> cells = new ArrayList<>(fresh.size());
            String[] hashes = new String[fresh.size()];
            String[] previous = new String[fresh.size()];
            for (int i = 0; i < fresh.size(); i++) {
                cells.add(UserActivityRowCells.of(fresh.get(i), seqs.get(i)));
                previous[i] = prev;
                prev = hashes[i] = chain.hasher().row(fresh.get(i).schemaVersion(),
                        UserActivityRowCells.texts(cells.get(i)), prev);
            }
            int[] inserted = jdbcTemplate.batchUpdate(insertSql(), new BatchPreparedStatementSetter() {
                @Override
                public void setValues(PreparedStatement statement, int index) throws SQLException {
                    UserActivityRowCells.bind(statement, cells.get(index), previous[index], hashes[index]);
                }

                @Override
                public int getBatchSize() {
                    return cells.size();
                }
            });
            int insertedRows = insertedRows(inserted);
            if (insertedRows != fresh.size()) {
                // строка, пропущенная из-за конфликта, оставила бы у следующей ссылку на несуществующего предшественника
                throw new IllegalStateException("User activity store skipped "
                        + (fresh.size() - insertedRows) + " of " + fresh.size() + " rows of the batch");
            }
            // голова называет последнюю из реально вставленных строк
            chain.moveHead(prev, seqs.get(seqs.size() - 1));
        } catch (DataAccessException storeFailure) {
            // за первой строкой текста причины база приводит текст команды INSERT: он попадёт
            // в отчёт о доставке, а оттуда — в журнал, который читают и выгружают
            String message = "User activity store rejected the batch: "
                    + firstLine(storeFailure.getMostSpecificCause().getMessage());
            throw rejectsContent(storeFailure)
                    ? new RejectedBatchException(message, storeFailure)
                    : new IllegalStateException(message, storeFailure);
        }
    }

    /**
     * Отказ по содержимому строки (класс SQLState 22 — данные, 23 — ограничение) повторится при
     * следующей попытке с тем же батчем. Нарушение уникальности сюда не входит: идентификаторы
     * отбрасываются заранее, а конфликт по номеру означает, что последовательность отстаёт, —
     * это неисправность базы, которую исправят на месте, а не свойство события.
     */
    private static boolean rejectsContent(DataAccessException storeFailure) {
        Throwable cause = storeFailure.getMostSpecificCause();
        String state = cause instanceof SQLException sql ? sql.getSQLState() : null;
        return state != null && !state.startsWith("23505")
                && (state.startsWith("22") || state.startsWith("23"));
    }

    /** Оператор вставки с целью конфликта, которую понимает база; база спрашивается один раз. */
    private String insertSql() {
        String sql = insertSql;
        if (sql == null) {
            String product = jdbcTemplate.execute(
                    (ConnectionCallback<String>) connection -> connection.getMetaData().getDatabaseProductName());
            sql = insertSql = INSERT_SQL.formatted("H2".equalsIgnoreCase(product) ? CONFLICT_ANY : CONFLICT_BY_ID);
        }
        return sql;
    }

    /**
     * События, которых в таблице ещё нет: без идентификатора, повторённые в том же батче и уже
     * лежащие в таблице — в цепочку второй раз не входят. Вызывается под блокировкой головы.
     */
    private List<UserActivityEvent> freshEvents(List<UserActivityEvent> events) {
        List<UserActivityEvent> unique = new ArrayList<>(events.size());
        Set<UUID> seen = new HashSet<>();
        for (UserActivityEvent event : events) {
            if (event != null && event.id() != null && seen.add(event.id())) {
                unique.add(event);
            }
        }
        Set<UUID> stored = chain.existingIds(unique.stream().map(UserActivityEvent::id).toList());
        unique.removeIf(event -> stored.contains(event.id()));
        return unique;
    }

    /** Сколько строк батча вставлено: строка, пропущенная из-за конфликта, даёт ноль. */
    private static int insertedRows(int[] results) {
        int inserted = 0;
        for (int result : results) {
            // драйвер без счётчика по строкам отдаёт SUCCESS_NO_INFO: строка считалась вставленной
            inserted += result == Statement.SUCCESS_NO_INFO ? 1 : Math.max(0, result);
        }
        return inserted;
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "";
        }
        int lineEnd = message.indexOf('\n');
        return (lineEnd < 0 ? message : message.substring(0, lineEnd)).replaceAll(";\\s*SQL statement:?", "");
    }
}
