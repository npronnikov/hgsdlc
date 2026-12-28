package ru.hgd.sdlc.adapters.persistence.useractivity;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import ru.hgd.sdlc.application.useractivity.model.UserActivityActor;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.DeleteRefused;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.PurgedRows;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityStoreTransactions;
import ru.hgd.sdlc.application.useractivity.service.UserActivityFacts;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Чтение и удаление строк журнала — на том же подключении к базе журнала, что и запись
 * ({@link AuditStore}), без JPA: у журнала свой пул и свои транзакции, и в общий persistence unit
 * платформы его таблицы не входят. Условия фильтра собираются по непустым полям.
 * <p>
 * Поиск по сущности идёт и по обратному индексу ссылок ({@code audit.user_activity_event_refs}):
 * фильтр {@code entity_id} находит события, где идентификатор — объект события или только назван
 * в {@code details}; поиск {@code q} словом-идентификатором находит и те, и другие точно.
 * <p>
 * Читателю факта записи — отдельный запрос ровно по столбцам {@link UserActivityFacts#COLUMNS}.
 */
public class JdbcUserActivityRepository implements UserActivityRepository, UserActivityFacts.ColumnReader {

    private static final String TABLE = "audit.user_activity_events";
    private static final String REFS = "audit.user_activity_event_refs";
    /** Номера строк, которые называют сущность: ссылка без типа или пара «тип, идентификатор». */
    private static final String REF_SEQS_BY_ID = "select r.seq from " + REFS + " r where r.entity_id = ?";
    private static final String REF_SEQS_BY_TYPE_AND_ID = "select r.seq from " + REFS
            + " r where r.entity_type = ? and r.entity_id = ?";
    private static final String NEWEST_FIRST = " order by occurred_at desc, seq desc";
    private static final RowMapper<UserActivityEventEntity> ROW = (row, index) -> UserActivityRows.map(row);
    /** Строка факта: заполняются только столбцы списка {@link UserActivityFacts#COLUMNS} — того же, что выбирает запрос. */
    private static final RowMapper<UserActivityEventEntity> FACT_ROW =
            (row, index) -> fact(row, UserActivityFacts.COLUMNS);
    private static final String FACT_COLUMNS = String.join(", ", UserActivityFacts.COLUMNS);

    /** Что выбирают ветки подсчёта и проверки наличия: уникальный номер строки — union не схлопывает разные строки в одну. */
    private static final String ROW_STAMP = "e.seq";

    private final JdbcTemplate jdbc;
    /** Удаление порции и подсчёт квоты — соединения и транзакции фоновой работы с долгим пределом. */
    private final JdbcTemplate maintenance;
    private final UserActivityStoreTransactions transactions;

    /**
     * @param reads       соединения читателя — страница, поиск, подсчёт — с пределом запроса читателя
     * @param maintenance соединения и транзакции очистки: удаление порции не обрывается пределом записи
     */
    public JdbcUserActivityRepository(JdbcTemplate reads, JdbcTemplate maintenance,
                                      UserActivityStoreTransactions transactions) {
        this.jdbc = reads;
        this.maintenance = maintenance;
        this.transactions = transactions;
    }

    @Override
    public List<UserActivityEventEntity> findEvents(UserActivityEventFilter filter, int offset, int limit) {
        return query(UserActivityRows.COLUMNS, ROW, filter, offset, limit);
    }

    /** Строка факта — тот же запрос и порядок, что {@link #findEvents}, но из базы уходят только столбцы факта. */
    @Override
    public List<UserActivityEventEntity> findFacts(UserActivityEventFilter filter, int offset, int limit) {
        return query(FACT_COLUMNS, FACT_ROW, filter, offset, limit);
    }

    /** Один запрос с двумя наборами столбцов: вся строка аудитору, только столбцы факта — читателю факта. */
    private List<UserActivityEventEntity> query(String columns, RowMapper<UserActivityEventEntity> mapper,
                                               UserActivityEventFilter filter, int offset, int limit) {
        Selection selection = select(filter);
        selection.bind(Math.max(limit, 0));
        selection.bind(Math.max(offset, 0));
        return jdbc.query("select " + columns + selection.sql(columns) + NEWEST_FIRST + " limit ? offset ?",
                mapper, selection.args().toArray());
    }

    /** Карточка записи аудитору: строка целиком, по уникальному номеру строки. */
    @Override
    public UserActivityEventEntity findEventBySeq(long seq) {
        return first(jdbc.query("select " + UserActivityRows.COLUMNS + " from " + TABLE + " where seq = ?", ROW, seq));
    }

    /** Карточка записи читателю факта: тот же номер строки, но из базы уходят только столбцы факта. */
    @Override
    public UserActivityEventEntity findFactBySeq(long seq) {
        return first(jdbc.query("select " + FACT_COLUMNS + " from " + TABLE + " where seq = ?", FACT_ROW, seq));
    }

    /** Есть ли строка за пределами первых {@code offset}: выборка читается до неё, а не считается целиком. */
    @Override
    public boolean exceeds(UserActivityEventFilter filter, long offset) {
        Selection selection = select(filter);
        selection.bind((int) Math.min(offset, Integer.MAX_VALUE));
        return !jdbc.query("select 1" + selection.sql(ROW_STAMP) + " limit 1 offset ?", (row, index) -> 1,
                selection.args().toArray()).isEmpty();
    }

    /**
     * Субъекты журнала — из самих записанных событий: по строке на логин, недавние сверху. Условие поиска —
     * подстрока без учёта регистра в записанном имени или логине; шаблонные знаки текста экранируются.
     */
    @Override
    public List<UserActivityActor> findActors(String search, int limit) {
        StringBuilder sql = new StringBuilder("select e.user_id, max(e.username_snapshot) as username_snapshot from ")
                .append(TABLE).append(" e where e.user_id is not null");
        List<Object> args = new ArrayList<>();
        if (search != null && !search.isBlank()) {
            String pattern = "%" + escapeLike(search.strip().toLowerCase(Locale.ROOT)) + "%";
            sql.append(" and (lower(e.username_snapshot) like ? escape '!' or lower(e.user_id) like ? escape '!')");
            args.add(pattern);
            args.add(pattern);
        }
        // последний «кто» сверху; при равенстве времени порядок устойчив — по логину
        sql.append(" group by e.user_id order by max(e.occurred_at) desc, e.user_id limit ?");
        args.add(limit);
        return jdbc.query(sql.toString(),
                (row, index) -> new UserActivityActor(row.getString("user_id"), row.getString("username_snapshot")),
                args.toArray());
    }

    private static <T> T first(List<T> rows) {
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** Строка факта из результата: читаются ровно столбцы {@code columns}; столбец без читателя — ошибка программы. */
    static UserActivityEventEntity fact(ResultSet row, List<String> columns) throws SQLException {
        UserActivityEventEntity.UserActivityEventEntityBuilder fact = UserActivityEventEntity.builder();
        for (String column : columns) {
            switch (column) {
                case "seq" -> fact.seq(row.getLong("seq"));
                case "occurred_at" -> fact.occurredAt(row.getObject("occurred_at", OffsetDateTime.class).toInstant());
                case "event_type" -> fact.eventType(UserActivityType.valueOf(row.getString("event_type")));
                case "action" -> fact.action(row.getString("action"));
                case "result" -> fact.result(ActivityResult.valueOf(row.getString("result")));
                case "status_code" -> fact.statusCode(row.getObject("status_code", Integer.class));
                default -> throw new IllegalStateException("No reader for fact column " + column);
            }
        }
        return fact.build();
    }

    @Override
    public long countEvents(UserActivityEventFilter filter) {
        Selection selection = select(filter);
        Long count = jdbc.queryForObject("select count(*)" + selection.sql(ROW_STAMP), Long.class, selection.args().toArray());
        return count == null ? 0 : count;
    }

    /** Срок хранения считают от момента записи строки ({@code stored_at} — часами базы), а не от времени события. */
    @Override
    public List<UUID> findExpiredIds(Collection<UserActivityType> eventTypes, Instant before, int limit) {
        // типы подставляются именами: база хранит код, а не элемент перечисления
        List<Object> args = new ArrayList<>(eventTypes.stream().map(Enum::name).toList());
        args.add(UserActivityRows.instant(before));
        args.add(limit);
        return jdbc.queryForList("select id from " + TABLE + " where event_type in (" + placeholders(eventTypes.size())
                + ") and stored_at < ? order by seq limit ?", UUID.class, args.toArray());
    }

    @Override
    public List<UserActivityEventEntity> findAllById(Collection<UUID> ids) {
        return findAllById(jdbc, ids);
    }

    /** В порядке времени события: архив получает порцию старейшими первыми, как она лежит в журнале. */
    private static List<UserActivityEventEntity> findAllById(JdbcTemplate template, Collection<UUID> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<UUID> all = List.copyOf(ids);
        return template.query("select " + UserActivityRows.COLUMNS + " from " + TABLE + " where id in (" + placeholders(all.size())
                + ") order by occurred_at, seq", ROW, all.toArray());
    }

    /** Первыми уходят старейшие по времени события ({@code occurred_at}), но записанные раньше границы ({@code stored_at}). */
    @Override
    public List<UUID> findOldestIds(Instant before, int limit) {
        return jdbc.queryForList("select id from " + TABLE + " where stored_at < ? order by occurred_at asc, seq asc limit ?",
                UUID.class, UserActivityRows.instant(before), limit);
    }

    @Override
    public long countAll() {
        Long count = maintenance.queryForObject("select count(*) from " + TABLE, Long.class);
        return count == null ? 0 : count;
    }

    @Override
    public PurgedRows deleteByIdIn(Collection<UUID> ids) {
        if (ids == null || ids.isEmpty()) {
            return PurgedRows.EMPTY;
        }
        return transactions.inTransaction(() -> {
            List<UserActivityEventEntity> rows = findAllById(maintenance, ids);
            List<UUID> all = List.copyOf(ids);
            try {
                maintenance.update("delete from " + TABLE + " where id in (" + placeholders(all.size()) + ")", all.toArray());
            } catch (DataAccessException failure) {
                // у роли подключения нет права DELETE (SQLState 42501): очистка узнаёт отказ по типу, не по тексту базы
                if (refused(failure)) {
                    throw new DeleteRefused("The role of the purge connection may not delete audit.user_activity_events", failure);
                }
                throw failure;
            }
            return PurgedRows.of(rows);
        });
    }

    private static boolean refused(DataAccessException failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && "42501".equals(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    /** {@code %}, {@code _} и сам {@code !} в тексте поиска — буквальные знаки, а не шаблон. */
    static String escapeLike(String text) {
        return text.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    private static String placeholders(int count) {
        return String.join(",", Collections.nCopies(count, "?"));
    }

    /**
     * Условия выборки по непустым полям фильтра: колонка за колонкой, аргументы — в том же порядке.
     * Таблица строк — под именем {@code e}: условия ссылки на неё из подзапроса.
     * <p>
     * Условия с альтернативой «объект события или ссылка из details» не соединяются через {@code or}:
     * с ним база проверяет индекс ссылок для каждой строки журнала. Каждая альтернатива — своя
     * ветка выборки над одной таблицей строк, а ветки объединяются ({@link Selection}) — база идёт
     * от индекса к строкам в каждой ветке сама.
     */
    private static Selection select(UserActivityEventFilter f) {
        Selection selection = new Selection();
        if (f.userId() != null && !f.userId().isBlank()) {
            selection.add(" and e.user_id = ?", f.userId());
        }
        if (f.eventTypes() != null && !f.eventTypes().isEmpty()) {
            List<String> types = List.copyOf(f.eventTypes());
            selection.add(" and e.event_type in (" + placeholders(types.size()) + ")", types.toArray());
        }
        if (f.projectId() != null) {
            selection.add(" and e.project_id = ?", f.projectId());
        }
        String entityType = f.entityType() == null || f.entityType().isBlank() ? null : f.entityType();
        String entityId = f.entityId() == null || f.entityId().isBlank() ? null : f.entityId().strip();
        if (entityId == null) {
            if (entityType != null) {
                selection.add(" and e.entity_type = ?", entityType);
            }
        } else if (entityType == null) {
            // объект события — или идентификатор только назван в details
            selection.either(new Clause(" and e.entity_id = ?", entityId),
                    new Clause(" and e.seq in (" + REF_SEQS_BY_ID + ")", entityId));
        } else {
            // тип относится к паре целиком: объект события этого типа или ссылка этого типа
            selection.either(new Clause(" and e.entity_type = ? and e.entity_id = ?", entityType, entityId),
                    new Clause(" and e.seq in (" + REF_SEQS_BY_TYPE_AND_ID + ")", entityType, entityId));
        }
        if (f.result() != null) {
            selection.add(" and e.result = ?", f.result().name());
        }
        if (f.from() != null) {
            selection.add(" and e.occurred_at >= ?", UserActivityRows.instant(f.from()));
        }
        if (f.to() != null) {
            selection.add(" and e.occurred_at <= ?", UserActivityRows.instant(f.to()));
        }
        if (f.search() != null && !f.search().isBlank()) {
            String term = f.search().strip();
            // поиск без учёта регистра, как в прежнем чтении через JPA: lower(колонка) like %текст%.
            // Шаблонные знаки текста экранируются: «%» ищет строку со знаком процента, а не весь журнал
            String pattern = "%" + escapeLike(term.toLowerCase(Locale.ROOT)) + "%";
            Clause byColumns = new Clause(" and (lower(e.action) like ? escape '!' or lower(e.entity_title_snapshot) like ? escape '!'"
                    + " or lower(e.entity_id) like ? escape '!' or lower(e.user_id) like ? escape '!'"
                    + " or lower(e.ip) like ? escape '!' or lower(e.request_id) like ? escape '!')",
                    pattern, pattern, pattern, pattern, pattern, pattern);
            if (UserActivityEventRefs.isIdentifier(term)) {
                // идентификатор — одно слово; в details он лежит не в колонке, и подстрочный поиск его не видит.
                // Совпадение точное: идентификаторы различаются регистром
                selection.either(byColumns, new Clause(" and e.seq in (" + REF_SEQS_BY_ID + ")", term));
            } else {
                selection.add(byColumns);
            }
        }
        if (f.cursorTime() != null && f.cursorSeq() != null) {
            selection.add(" and (e.occurred_at < ? or (e.occurred_at = ? and e.seq < ?))",
                    UserActivityRows.instant(f.cursorTime()), UserActivityRows.instant(f.cursorTime()), f.cursorSeq());
        }
        return selection;
    }

    /** Условие выборки с его аргументами. */
    private record Clause(String sql, List<Object> args) {
        Clause(String sql, Object... args) {
            this(sql, List.of(args));
        }
    }

    /**
     * Хвост запроса: таблица и условия выборки; аргументы — в том же порядке, что и знаки вопроса.
     * Общие условия — в каждой ветке; условия с альтернативами дают по ветке на каждую комбинацию
     * выбора (объект или ссылка × колонки или индекс ссылок — до четырёх веток), ветки объединяются
         * без повторов строк. Ветки читают тот же набор столбцов {@code projection}, что и весь запрос.
         */
    private static final class Selection {
        private final List<Clause> common = new ArrayList<>();
        /** Условия с альтернативами: в каждой паре первая ветка — по колонкам строки, вторая — по индексу ссылок. */
        private final List<List<Clause>> alternatives = new ArrayList<>();
        /** Аргументы после условий выборки (лимит и смещение страницы). */
        private final List<Object> after = new ArrayList<>();

        void add(Clause clause) {
            common.add(clause);
        }

        void add(String sql, Object... args) {
            add(new Clause(sql, args));
        }

        void either(Clause byColumns, Clause byReferences) {
            alternatives.add(List.of(byColumns, byReferences));
        }

        /** @param projection что выбирают ветки: вся строка или только столбцы факта */
        String sql(String projection) {
            if (alternatives.isEmpty()) {
                return " from " + TABLE + " e where 1 = 1" + text(common);
            }
            StringBuilder sql = new StringBuilder(" from (");
            List<List<Clause>> branches = branches();
            for (int i = 0; i < branches.size(); i++) {
                sql.append(i == 0 ? "" : " union ").append("select ").append(projection).append(" from ").append(TABLE)
                        .append(" e where 1 = 1").append(text(common)).append(text(branches.get(i)));
            }
            return sql.append(") e").toString();
        }

        void bind(Object value) {
            after.add(value);
        }

        /** Аргументы — в порядке знаков вопроса: общие условия повторяются в каждой ветке. */
        List<Object> args() {
            List<Object> args = new ArrayList<>();
            if (alternatives.isEmpty()) {
                args.addAll(args(common));
            } else {
                branches().forEach(branch -> {
                    args.addAll(args(common));
                    args.addAll(args(branch));
                });
            }
            args.addAll(after);
            return args;
        }

        /** Ветки — декартово произведение альтернатив: порядок устойчив, аргументы веток — в том же порядке. */
        private List<List<Clause>> branches() {
            List<List<Clause>> branches = new ArrayList<>();
            branches.add(List.of());
            for (List<Clause> pair : alternatives) {
                List<List<Clause>> expanded = new ArrayList<>(branches.size() * pair.size());
                for (List<Clause> branch : branches) {
                    for (Clause choice : pair) {
                        List<Clause> next = new ArrayList<>(branch);
                        next.add(choice);
                        expanded.add(next);
                    }
                }
                branches = expanded;
            }
            return branches;
        }

        private static String text(List<Clause> clauses) {
            StringBuilder text = new StringBuilder();
            clauses.forEach(clause -> text.append(clause.sql()));
            return text.toString();
        }

        private static List<Object> args(List<Clause> clauses) {
            List<Object> args = new ArrayList<>();
            clauses.forEach(clause -> args.addAll(clause.args()));
            return args;
        }
    }
}
