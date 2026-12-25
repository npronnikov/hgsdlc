package ru.hgd.sdlc.adapters.persistence.useractivity;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.application.useractivity.service.UserActivityFacts;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.sql.ResultSet;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;

/**
 * Чтение факта записи из базы: запрос выбирает только столбцы маски — явным списком из одного
 * {@link UserActivityFacts#COLUMNS}, — а маппер строки заполняет только их. Полный читатель
 * (аудитор) читает строку целиком, как и раньше.
 */
class JdbcUserActivityRepositoryFactsTest {

    private static final Instant T0 = Instant.parse("2026-11-23T10:00:00Z");
    private static final String FACT_COLUMNS = String.join(", ", UserActivityFacts.COLUMNS);
    private static final String TAIL = " order by occurred_at desc, seq desc limit ? offset ?";
    private static final UserActivityEventFilter NOTHING =
            new UserActivityEventFilter(null, null, null, null, null, null, null, null, null, null, null);
    /** Имена скрытых столбцов строки — не должны звучать в запросе, который доступен читателю факта. */
    private static final List<String> HIDDEN = List.of(
            "user_id", "username_snapshot", "entity_", "project_id", " ip", "user_agent", "http_", "request_id",
            "on_behalf_of", "details_json", "session_id", "auth_method", "source_node", "error_",
            "is_scheduled", "coalesce_count", "schema_version", " id", "e.*");

    // запрос факта выбирает из базы только столбцы маски: время, класс действия, результат и статус ответа
    @Test
    void factQuerySelectsOnlyTheFactColumns() {
        RecordingJdbc jdbc = new RecordingJdbc();

        new JdbcUserActivityRepository(jdbc, null, null).findFacts(NOTHING, 1, 2);

        assertThat(jdbc.sqls).containsExactly("select " + FACT_COLUMNS + " from audit.user_activity_events e where 1 = 1" + TAIL);
        assertThat(projections(jdbc.sqls.get(0))).containsExactly(FACT_COLUMNS);
        assertThat(FACT_COLUMNS.split(", ")).containsExactly("seq", "occurred_at", "event_type", "action", "result", "status_code");
        assertThat(jdbc.args).hasSize(1);
        assertThat(jdbc.args.get(0)).containsExactly(2, 1);
    }

    // страница по курсору — тот же список столбцов, лимит и нулевое смещение
    @Test
    void factPageByCursorReadsTheSameColumnsFromTheFirstRow() {
        RecordingJdbc jdbc = new RecordingJdbc();

        new JdbcUserActivityRepository(jdbc, null, null).findFacts(NOTHING, 51);

        assertThat(jdbc.sqls).containsExactly("select " + FACT_COLUMNS + " from audit.user_activity_events e where 1 = 1" + TAIL);
        assertThat(jdbc.args).hasSize(1);
        assertThat(jdbc.args.get(0)).containsExactly(51, 0);
    }

    // фильтры самого события — тип, результат, время и курсор — идут по разрешённым столбцам: в тексте запроса факта
    // нет ни одного скрытого столбца
    @Test
    void factQueryWithEventFiltersNamesNoHiddenColumn() {
        RecordingJdbc jdbc = new RecordingJdbc();
        UserActivityEventFilter eventFilters = new UserActivityEventFilter(null, List.of("LOGIN"), null, null, null,
                ActivityResult.FAILURE, T0, T0.plusSeconds(60), null, T0.plusSeconds(30), 77L);

        new JdbcUserActivityRepository(jdbc, null, null).findFacts(eventFilters, 50);

        assertThat(projections(jdbc.sqls.get(0))).containsExactly(FACT_COLUMNS);
        assertThat(jdbc.sqls.get(0))
                .contains("e.event_type in (?)", "e.result = ?", "e.occurred_at >= ?", "e.occurred_at <= ?",
                        "e.occurred_at < ? or (e.occurred_at = ? and e.seq < ?)");
        for (String hidden : HIDDEN) {
            assertThat(jdbc.sqls.get(0)).as("hidden column %s in a fact query", hidden.strip()).doesNotContain(hidden);
        }
    }

    // и во внутренних ветках выборки (объект события или ссылка из details) — те же столбцы факта, а не вся строка
    @Test
    void factQueryBranchesSelectTheSameFactColumns() {
        RecordingJdbc jdbc = new RecordingJdbc();

        new JdbcUserActivityRepository(jdbc, null, null).findFacts(byEntity("run", "r-1"), 50);

        String first = "select " + FACT_COLUMNS + " from audit.user_activity_events e where 1 = 1 and e.entity_type = ?"
                + " and e.entity_id = ?";
        String second = "select " + FACT_COLUMNS + " from audit.user_activity_events e where 1 = 1 and e.seq in"
                + " (select r.seq from audit.user_activity_event_refs r where r.entity_type = ? and r.entity_id = ?)";
        assertThat(jdbc.sqls).containsExactly("select " + FACT_COLUMNS + " from (" + first + " union " + second + ") e" + TAIL);
        assertThat(projections(jdbc.sqls.get(0))).containsExactly(FACT_COLUMNS, FACT_COLUMNS, FACT_COLUMNS);
        assertThat(jdbc.args).hasSize(1);
        assertThat(jdbc.args.get(0)).containsExactly("run", "r-1", "run", "r-1", 50, 0);
    }

    // полный читатель (аудитор) читает строку целиком со всеми столбцами
    @Test
    void wholeRowQueriesAreUnchanged() {
        RecordingJdbc jdbc = new RecordingJdbc();
        JdbcUserActivityRepository repository = new JdbcUserActivityRepository(jdbc, null, null);

        repository.findEvents(NOTHING, 50);
        repository.findEvents(NOTHING, 1, 2);

        String whole = "select " + UserActivityRows.COLUMNS + " from audit.user_activity_events e where 1 = 1" + TAIL;
        assertThat(jdbc.sqls).containsExactly(whole, whole);
        assertThat(projections(whole)).containsExactly(UserActivityRows.COLUMNS);
        assertThat(UserActivityRows.COLUMNS).startsWith("seq, id, occurred_at, user_id, username_snapshot, event_type")
                .endsWith("error_message, schema_version, stored_at");
        assertThat(jdbc.args).hasSize(2);
        assertThat(jdbc.args.get(0)).containsExactly(50, 0);
        assertThat(jdbc.args.get(1)).containsExactly(2, 1);
    }

    // ветки выборки полного читателя по-прежнему читают всю строку
    @Test
    void wholeRowBranchesStillSelectTheWholeRow() {
        RecordingJdbc jdbc = new RecordingJdbc();
        JdbcUserActivityRepository repository = new JdbcUserActivityRepository(jdbc, null, null);

        repository.findEvents(byEntity("run", "r-1"), 50);
        repository.countEvents(byEntity("run", "r-1"));

        assertThat(projections(jdbc.sqls.get(0))).containsExactly(UserActivityRows.COLUMNS, UserActivityRows.COLUMNS,
                UserActivityRows.COLUMNS);
        // подсчёт и проверка наличия выбирают в ветках уникальный номер строки: union схлопнул бы одинаковые константы в одну строку
        assertThat(projections(jdbc.sqls.get(1))).containsExactly("count(*)", "e.seq", "e.seq");

        repository.exceeds(byEntity("run", "r-1"), 10_000);

        assertThat(jdbc.sqls.get(2)).startsWith("select 1 from (select e.seq").endsWith(" limit 1 offset ?");
        assertThat(jdbc.sqls.get(2)).doesNotContain("count(");
    }

    // маппер, который получает запрос факта, читает только столбцы списка — по именам из него; прочие поля строки не заполняет
    @Test
    void factRowMapperReadsOnlyTheFactColumns() throws Exception {
        ResultSet row = factRow();
        RecordingJdbc jdbc = new RecordingJdbc();
        new JdbcUserActivityRepository(jdbc, null, null).findFacts(NOTHING, 50);
        // обращения при подготовке значений не считаются: интересует только то, что маппер прочёл сам
        clearInvocations(row);

        UserActivityEventEntity fact = (UserActivityEventEntity) jdbc.mapper.mapRow(row, 0);

        assertThat(columnsRead(row)).containsExactlyElementsOf(UserActivityFacts.COLUMNS);
        assertThat(fact.getSeq()).isEqualTo(7L);
        assertThat(fact.getOccurredAt()).isEqualTo(T0);
        assertThat(fact.getEventType()).isEqualTo(UserActivityType.USER_MUTATION);
        assertThat(fact.getAction()).isEqualTo("projects.update");
        assertThat(fact.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(fact.getStatusCode()).isEqualTo(409);
        // контекст, данные и служебные столбцы не прочитаны: у строки факта их нет
        assertThat(fact.getId()).isNull();
        assertThat(fact.getUserId()).isNull();
        assertThat(fact.getUsernameSnapshot()).isNull();
        assertThat(fact.getEntityType()).isNull();
        assertThat(fact.getEntityId()).isNull();
        assertThat(fact.getEntityTitleSnapshot()).isNull();
        assertThat(fact.getProjectId()).isNull();
        assertThat(fact.getIp()).isNull();
        assertThat(fact.getUserAgent()).isNull();
        assertThat(fact.getHttpMethod()).isNull();
        assertThat(fact.getHttpPath()).isNull();
        assertThat(fact.getRequestId()).isNull();
        assertThat(fact.getOnBehalfOf()).isNull();
        assertThat(fact.getSessionId()).isNull();
        assertThat(fact.getAuthMethod()).isNull();
        assertThat(fact.getSourceNode()).isNull();
        assertThat(fact.getErrorMessage()).isNull();
        assertThat(fact.getDetailsJson()).isNull();
        assertThat(fact.getErrorCode()).isNull();
        assertThat(fact.isScheduled()).isFalse();
        assertThat(fact.getCoalesceCount()).isZero();
        assertThat(fact.getSchemaVersion()).isZero();
    }

    // у события вне запроса HTTP-статуса нет: столбец читается и остаётся пустым
    @Test
    void absentStatusCodeStaysAbsent() throws Exception {
        ResultSet row = factRow();
        when(row.getString("event_type")).thenReturn("AUDIT_DELIVERY_FAILED");
        when(row.getObject("status_code", Integer.class)).thenReturn(null);

        UserActivityEventEntity fact = JdbcUserActivityRepository.fact(row, UserActivityFacts.COLUMNS);

        assertThat(fact.getEventType()).isEqualTo(UserActivityType.AUDIT_DELIVERY_FAILED);
        assertThat(fact.getStatusCode()).isNull();
    }

    // столбец списка без читателя — ошибка программы, а не молча пустое поле: список расширили, чтение не добавили
    @Test
    void columnWithoutReaderIsAProgramError() {
        ResultSet row = mock(ResultSet.class);

        assertThatThrownBy(() -> JdbcUserActivityRepository.fact(row, List.of("user_id")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("No reader for fact column user_id");
    }

    /** Строка результата, в которой заполнен каждый столбец факта. */
    private static ResultSet factRow() throws Exception {
        ResultSet row = mock(ResultSet.class);
        when(row.getLong("seq")).thenReturn(7L);
        when(row.getObject("occurred_at", OffsetDateTime.class)).thenReturn(OffsetDateTime.ofInstant(T0, ZoneOffset.UTC));
        when(row.getString("event_type")).thenReturn("USER_MUTATION");
        when(row.getString("action")).thenReturn("projects.update");
        when(row.getString("result")).thenReturn("FAILURE");
        when(row.getObject("status_code", Integer.class)).thenReturn(409);
        return row;
    }

    /** Столбцы, которые маппер прочитал из строки результата, — в порядке чтения. */
    private static List<String> columnsRead(ResultSet row) {
        return mockingDetails(row).getInvocations().stream()
                .filter(call -> call.getMethod().getName().startsWith("get"))
                .map(call -> (String) call.getArgument(0))
                .toList();
    }

    /**
     * Что выбирает каждый {@code select} запроса над строками журнала — от {@code select} до {@code from}:
     * сам запрос и его ветки выборки, лежащие на первом уровне вложенности. Подзапросы индекса ссылок
     * ({@code select r.seq ...}) вложены глубже и выбирают не столбцы строки журнала — не в счёт.
     */
    private static List<String> projections(String sql) {
        List<String> projections = new ArrayList<>();
        int depth = 0;
        for (int i = 0; i < sql.length(); i++) {
            char sign = sql.charAt(i);
            if (sign == '(') {
                depth++;
            } else if (sign == ')') {
                depth--;
            } else if (depth < 2 && sql.startsWith("select ", i)) {
                projections.add(sql.substring(i + "select ".length(), sql.indexOf(" from", i)));
            }
        }
        return projections;
    }

    private static UserActivityEventFilter byEntity(String entityType, String entityId) {
        return new UserActivityEventFilter(null, null, null, entityType, entityId, null, null, null, null, null, null);
    }

    /** Заглушка шаблона JDBC: запоминает текст запроса, его аргументы и маппера, строк не возвращает. */
    private static final class RecordingJdbc extends JdbcTemplate {
        private final List<String> sqls = new ArrayList<>();
        private final List<Object[]> args = new ArrayList<>();
        private RowMapper<?> mapper;

        @Override
        public <T> List<T> query(String sql, RowMapper<T> rowMapper, Object... args) {
            sqls.add(sql);
            this.args.add(args);
            mapper = rowMapper;
            return List.of();
        }

        @Override
        public <T> T queryForObject(String sql, Class<T> requiredType, Object... args) {
            sqls.add(sql);
            this.args.add(args);
            return null;
        }
    }
}
