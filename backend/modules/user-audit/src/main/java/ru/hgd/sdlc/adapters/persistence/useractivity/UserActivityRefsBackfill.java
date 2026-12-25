package ru.hgd.sdlc.adapters.persistence.useractivity;

import liquibase.change.custom.CustomTaskChange;
import liquibase.database.Database;
import liquibase.database.jvm.JdbcConnection;
import liquibase.exception.CustomChangeException;
import liquibase.exception.SetupException;
import liquibase.exception.ValidationErrors;
import liquibase.resource.ResourceAccessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEventJson;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import ru.hgd.sdlc.application.useractivity.config.AuditJournalDefaults;

/**
 * Заполнение обратного индекса ссылок для строк, записанных до {@code audit-007} (изменение
 * {@code audit-008}). Ссылки каждой строки выводятся из {@code details_json} тем же правилом, что
 * и при записи ({@link UserActivityEventRefs#of}), — поэтому строка получает те же ссылки,
 * записана ли она событием или восстановлена из базы.
 * <p>
 * Вывод ссылок из JSON не выразить SQL, одинаково читаемым на Postgres и H2, — его выполняет класс
 * приложения. Строки читаются партиями по {@value AuditJournalDefaults.Refs#BACKFILL_BATCH} по номеру: память не растёт с размером
 * журнала. Партия вставляется и фиксируется отдельно: прерванное заполнение продолжается со
 * следующего старта, а вставка пропускает уже лежащие ссылки — повтор ничего не меняет.
 * <p>
 * Вставка берёт строку события из базы в том же операторе: событие, удалённое очисткой между чтением
 * партии и вставкой, ссылок не получает и внешнему ключу не противоречит.
 */
public final class UserActivityRefsBackfill implements CustomTaskChange {

    private static final Logger log = LoggerFactory.getLogger(UserActivityRefsBackfill.class);

    private static final String PAGE_SQL = """
            SELECT seq, entity_type, entity_id, project_id, session_id, details_json
            FROM audit.user_activity_events WHERE seq > ? ORDER BY seq LIMIT ?""";
    /** Строка-конструктор ссылки с явными типами: параметры в списке выборки H2 считает неверно, а без типа Postgres читает их как text. */
    private static final String REF_ROW = "(CAST(? AS BIGINT), CAST(? AS VARCHAR(64)), CAST(? AS VARCHAR(128)))";
    /**
     * Одна команда на Postgres и H2: ссылка вставляется, только если событие ещё есть и ссылки нет.
     */
    private static final String INSERT_SQL = """
            INSERT INTO audit.user_activity_event_refs (seq, entity_type, entity_id)
            SELECT v.seq, v.entity_type, v.entity_id
            FROM (VALUES %s) AS v(seq, entity_type, entity_id)
            WHERE EXISTS (SELECT 1 FROM audit.user_activity_events e WHERE e.seq = v.seq)
                AND NOT EXISTS (SELECT 1 FROM audit.user_activity_event_refs r
                    WHERE r.seq = v.seq AND r.entity_type = v.entity_type AND r.entity_id = v.entity_id)""";

    @Override
    public void execute(Database database) throws CustomChangeException {
        // соединение Liquibase: та же транзакция изменения, что у остальных его операторов
        Connection connection = ((JdbcConnection) database.getConnection()).getUnderlyingConnection();
        try {
            long indexed = fill(new JdbcTemplate(new SingleConnectionDataSource(connection, true)), connection);
            log.info("user_activity_refs_backfilled refs={}", indexed);
        } catch (SQLException | DataAccessException ex) {
            throw new CustomChangeException("Could not index activity journal references: " + reason(ex), ex);
        }
    }

    /**
     * Читает строки от начала журнала и вставляет недостающие ссылки; после каждой партии — коммит,
     * если соединение держит транзакцию (Liquibase ведёт изменение в транзакции). Возвращает число
     * вставленных ссылок.
     */
    static long fill(JdbcTemplate jdbc, Connection connection) throws SQLException {
        boolean transactional = !connection.getAutoCommit();
        long after = 0;
        long inserted = 0;
        while (true) {
            List<Indexed> page = read(jdbc, after);
            if (page.isEmpty()) {
                return inserted;
            }
            inserted += write(jdbc, page);
            if (transactional) {
                connection.commit();
            }
            after = page.get(page.size() - 1).seq();
            if (page.size() < AuditJournalDefaults.Refs.BACKFILL_BATCH) {
                return inserted;
            }
        }
    }

    /** Партия строк с выведенными из них ссылками. */
    private record Indexed(long seq, List<UserActivityEventRefs.Ref> refs) {
    }

    private static List<Indexed> read(JdbcTemplate jdbc, long after) {
        return jdbc.query(PAGE_SQL, statement -> {
            statement.setLong(1, after);
            statement.setInt(2, AuditJournalDefaults.Refs.BACKFILL_BATCH);
        }, (row, index) -> {
            long seq = row.getLong("seq");
            return new Indexed(seq, UserActivityEventRefs.of(event(row)));
        });
    }

    /** Событие в объёме, из которого выводятся ссылки: остальное строке индекса не нужно. */
    private static UserActivityEvent event(ResultSet row) throws SQLException {
        return new UserActivityEvent(null, null, null, null, null, null, null,
                row.getString("entity_type"), row.getString("entity_id"), null,
                UserActivityRows.identifier(row, "project_id"), null, null, null, null, null, null, null, null, null,
                false, 1, UserActivityEventJson.readDetails(row.getString("details_json")),
                row.getString("session_id"), null, null, null);
    }

    /** Вставляет ссылки партии и возвращает число добавленных: уже лежащие пропускаются базой. */
    private static int write(JdbcTemplate jdbc, List<Indexed> page) {
        List<Object[]> refs = new ArrayList<>();
        for (Indexed indexed : page) {
            for (UserActivityEventRefs.Ref ref : indexed.refs()) {
                refs.add(new Object[]{indexed.seq(), ref.entityType(), ref.entityId()});
            }
        }
        int inserted = 0;
        for (int from = 0; from < refs.size(); from += AuditJournalDefaults.Refs.REFS_PER_STATEMENT) {
            inserted += insertChunk(jdbc, refs.subList(from, Math.min(from + AuditJournalDefaults.Refs.REFS_PER_STATEMENT, refs.size())));
        }
        return inserted;
    }

    private static int insertChunk(JdbcTemplate jdbc, List<Object[]> refs) {
        try {
            return jdbc.update(INSERT_SQL.formatted(String.join(",", Collections.nCopies(refs.size(), REF_ROW))), args(refs));
        } catch (DataAccessException failure) {
            if (!isForeignKeyViolation(failure)) {
                throw failure;
            }
            // строку события удалила очистка, пока партия читалась: ссылки оставшихся строк вставляются без неё
            List<Object[]> alive = refs.stream().filter(ref -> exists(jdbc, (Long) ref[0])).toList();
            if (alive.size() == refs.size()) {
                throw failure;
            }
            return alive.isEmpty() ? 0
                    : jdbc.update(INSERT_SQL.formatted(String.join(",", Collections.nCopies(alive.size(), REF_ROW))), args(alive));
        }
    }

    private static Object[] args(List<Object[]> refs) {
        Object[] args = new Object[refs.size() * 3];
        for (int i = 0; i < refs.size(); i++) {
            System.arraycopy(refs.get(i), 0, args, i * 3, 3);
        }
        return args;
    }

    private static boolean isForeignKeyViolation(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && "23503".equals(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    private static boolean exists(JdbcTemplate jdbc, long seq) {
        Long found = jdbc.queryForObject("SELECT count(*) FROM audit.user_activity_events WHERE seq = ?", Long.class, seq);
        return found != null && found > 0;
    }

    private static String reason(Exception ex) {
        String message = ex.getMessage();
        if (message == null || message.isBlank()) {
            return ex.getClass().getSimpleName();
        }
        int lineEnd = message.indexOf('\n');
        return lineEnd < 0 ? message : message.substring(0, lineEnd);
    }

    @Override
    public String getConfirmationMessage() {
        return "Activity journal event references are indexed";
    }

    @Override
    public void setUp() throws SetupException {
    }

    @Override
    public void setFileOpener(ResourceAccessor resourceAccessor) {
    }

    @Override
    public ValidationErrors validate(Database database) {
        return new ValidationErrors();
    }
}
