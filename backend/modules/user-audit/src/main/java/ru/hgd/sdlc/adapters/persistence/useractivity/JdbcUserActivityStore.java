package ru.hgd.sdlc.adapters.persistence.useractivity;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;

/**
 * Адаптер записи событий журнала в базу. Работает с контрактом события, а не со строкой JPA:
 * тот же код кладёт в таблицу события площадки и события, прочитанные из Kafka.
 * <p>
 * Вставка идемпотентна по идентификатору и идёт без блокировок: строки, которые уже лежат в таблице,
 * отбираются заранее, остальные уходят с {@code ON CONFLICT DO NOTHING} — повторная доставка, в том
 * числе одновременная на двух экземплярах, не создаёт второй строки и не меняет существующую,
 * журнал остаётся append-only. Номер {@code seq} строка берёт из sequence; опоздавшие события
 * упорядочены по времени записи, их собственное время остаётся в {@code occurred_at}.
 * <p>
 * Вместе со строкой в той же транзакции записываются её ссылки на сущности — обратный индекс поиска
 * по идентификатору ({@link UserActivityEventRefs}).
 * <p>
 * {@link #append} всегда пишет своей транзакцией: событие переживёт откат транзакции вызывающего
 * (неудачный вход) и не зависит от её коммита — журнал не присоединяется к транзакции бизнес-операции.
 */
public class JdbcUserActivityStore implements UserActivityEventSink {

    static final String INSERT_SQL = "INSERT INTO audit.user_activity_events (%s) VALUES (%s) %s";
    private static final String TABLE = "audit.user_activity_events";
    /** Идемпотентность — по идентификатору: конфликт по другому ограничению не пропускается молча. */
    private static final String CONFLICT_BY_ID = "ON CONFLICT (id) DO NOTHING";
    /** H2 цели конфликта не разбирает: там пропускается любой конфликт. */
    private static final String CONFLICT_ANY = "ON CONFLICT DO NOTHING";
    private static final String REFS_CONFLICT_BY_KEY = "ON CONFLICT (seq, entity_type, entity_id) DO NOTHING";
    /** Ссылки вставленных строк — следом за ними и в той же транзакции: отказ ссылок откатывает и строки. */
    static final String REFS_SQL = """
            INSERT INTO audit.user_activity_event_refs (seq, entity_type, entity_id)
            VALUES (?, ?, ?)
            %s
            """;
    private static final String EXISTING_IDS_SQL = "SELECT id FROM audit.user_activity_events WHERE id IN (%s)";
    private static final String STORED_SEQS_SQL = "SELECT id, seq FROM audit.user_activity_events WHERE id IN (%s)";

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate ownTransaction;
    private volatile Sql sql;

    public JdbcUserActivityStore(JdbcTemplate jdbcTemplate, PlatformTransactionManager transactionManager) {
        this.jdbcTemplate = jdbcTemplate;
        this.ownTransaction = new TransactionTemplate(transactionManager);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public void append(List<UserActivityEvent> events) {
        if (events == null || events.isEmpty()) {
            return;
        }
        ownTransaction.executeWithoutResult(status -> insert(events));
    }

    private void insert(List<UserActivityEvent> events) {
        try {
            List<UserActivityEvent> fresh = freshEvents(events);
            if (fresh.isEmpty()) {
                return;
            }
            Sql resolved = sql();
            List<Object[]> cells = new ArrayList<>(fresh.size());
            for (UserActivityEvent event : fresh) {
                cells.add(UserActivityRowCells.of(event));
            }
            jdbcTemplate.batchUpdate(resolved.insert(), new BatchPreparedStatementSetter() {
                @Override
                public void setValues(PreparedStatement statement, int index) throws SQLException {
                    UserActivityRowCells.bind(statement, cells.get(index), resolved.jsonb());
                }

                @Override
                public int getBatchSize() {
                    return cells.size();
                }
            });
            Map<UUID, Long> seqs = storedSeqs(fresh);
            // H2 не разбирает цель конфликта и пропускает любой: строка, потерянная по другому ограничению, не исчезает молча
            if (seqs.size() != fresh.size()) {
                throw new IllegalStateException("User activity store skipped " + (fresh.size() - seqs.size())
                        + " of " + fresh.size() + " rows of the batch");
            }
            insertRefs(resolved.refs(), fresh, seqs);
        } catch (DataAccessException storeFailure) {
            // за первой строкой текста причины база приводит текст команды INSERT: он попадёт
            // в отчёт о доставке, а оттуда — в журнал, который читают и выгружают
            String message = "User activity store rejected the batch: "
                    + firstLine(storeFailure.getMostSpecificCause().getMessage());
            // исходное исключение несёт текст команды INSERT и все значения строки: оно остаётся здесь,
            // а наружу уходит причина без них — исключение целиком попадает в журнал приложения
            Throwable cause = quietCause(storeFailure);
            throw rejectsContent(storeFailure)
                    ? new RejectedBatchException(message, cause)
                    : new IllegalStateException(message, cause);
        }
    }

    /** Ссылки записанных строк — обратный индекс поиска по идентификатору; у повторно доставленного события они на месте. */
    private void insertRefs(String sql, List<UserActivityEvent> events, Map<UUID, Long> seqs) {
        List<Object[]> refs = new ArrayList<>();
        for (UserActivityEvent event : events) {
            for (UserActivityEventRefs.Ref ref : UserActivityEventRefs.of(event)) {
                refs.add(new Object[]{seqs.get(event.id()), ref.entityType(), ref.entityId()});
            }
        }
        if (!refs.isEmpty()) {
            jdbcTemplate.batchUpdate(sql, refs);
        }
    }

    /** Номера строк батча, которые лежат в таблице после вставки. */
    private Map<UUID, Long> storedSeqs(List<UserActivityEvent> events) {
        List<UUID> ids = events.stream().map(UserActivityEvent::id).toList();
        Map<UUID, Long> seqs = new HashMap<>();
        jdbcTemplate.query(STORED_SEQS_SQL.formatted(placeholders(ids.size())),
                (RowCallbackHandler) row -> seqs.put(UserActivityRows.uuid(row.getObject("id")), row.getLong("seq")),
                ids.toArray());
        return seqs;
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

    /** Операторы вставки с целью конфликта, которую понимает база; база спрашивается один раз. */
    private Sql sql() {
        Sql resolved = sql;
        if (resolved == null) {
            String product = jdbcTemplate.execute(
                    (ConnectionCallback<String>) connection -> connection.getMetaData().getDatabaseProductName());
            boolean h2 = "H2".equalsIgnoreCase(product);
            String conflict = h2 ? CONFLICT_ANY : CONFLICT_BY_ID;
            resolved = sql = new Sql(
                    INSERT_SQL.formatted(String.join(", ", UserActivityRowCells.COLUMNS), insertValues(h2), conflict),
                    REFS_SQL.formatted(h2 ? CONFLICT_ANY : REFS_CONFLICT_BY_KEY), !h2);
        }
        return resolved;
    }

    /**
     * События батча с уникальным идентификатором, которых нет в таблице: повтор в том же батче
     * и повторная доставка отбрасываются.
     */
    private List<UserActivityEvent> freshEvents(List<UserActivityEvent> events) {
        List<UserActivityEvent> unique = new ArrayList<>(events.size());
        Set<UUID> seen = new HashSet<>();
        for (UserActivityEvent event : events) {
            if (event != null && event.id() != null && seen.add(event.id())) {
                unique.add(event);
            }
        }
        if (unique.isEmpty()) {
            return unique;
        }
        Set<UUID> stored = new HashSet<>(jdbcTemplate.queryForList(
                EXISTING_IDS_SQL.formatted(placeholders(unique.size())), UUID.class, seen.toArray()));
        unique.removeIf(event -> stored.contains(event.id()));
        return unique;
    }

    /**
     * Значения INSERT по колонкам строки; {@code stored_at} пишется базой и в список не входит.
     * details на PostgreSQL приводятся к jsonb: недопустимый JSON база отвергает.
     */
    private static String insertValues(boolean h2) {
        StringJoiner values = new StringJoiner(", ");
        for (String column : UserActivityRowCells.COLUMNS) {
            values.add(!h2 && "details_json".equals(column) ? "CAST(? AS JSONB)" : "?");
        }
        return values.toString();
    }

    private static String placeholders(int count) {
        return String.join(",", Collections.nCopies(count, "?"));
    }

    /** Причина отказа базы без текста команды и значений: класс, состояние SQL и первая строка текста. */
    private static Throwable quietCause(DataAccessException failure) {
        Throwable root = failure.getMostSpecificCause();
        String sqlState = root instanceof SQLException sql ? sql.getSQLState() : null;
        return new IllegalStateException(root.getClass().getSimpleName() + (sqlState == null ? "" : " SQLState " + sqlState)
                + ": " + firstLine(root.getMessage()));
    }

    private static String firstLine(String message) {
        if (message == null) {
            return "";
        }
        int lineEnd = message.indexOf('\n');
        return (lineEnd < 0 ? message : message.substring(0, lineEnd)).replaceAll(";\\s*SQL statement:?", "");
    }

    /** {@code jsonb} — база PostgreSQL: details вставляются с приведением к jsonb. */
    private record Sql(String insert, String refs, boolean jsonb) {
    }
}
