package ru.hgd.sdlc.useractivity;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink.RejectedBatchException;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;


import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Адаптер записи событий в базу на настоящей схеме журнала (H2, Liquibase): событие контракта,
 * записанное адаптером, читается журналом; повтор записи не меняет строку; доказательное событие
 * разделяет транзакцию с бизнес-операцией.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
class JdbcUserActivityStoreIntegrationTest {

    private static final UUID PROJECT = UUID.fromString("11111111-1111-1111-1111-111111111111");

    @Autowired
    private JdbcUserActivityStore store;
    @Autowired
    private UserActivityRepository repository;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private ApplicationContext applicationContext;

    @BeforeEach
    void clearJournal() {
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
    }

    private UserActivityEventEntity row(UUID id) {
        return repository.findAllById(List.of(id)).stream().findFirst().orElseThrow();
    }

    private boolean stored(UUID id) {
        return !repository.findAllById(List.of(id)).isEmpty();
    }

    @Test
    void appendedEventIsReadBackByTheJournalWithEveryField() {
        UserActivityEvent event = event("alice", "auth.login");

        store.append(List.of(event));

        UserActivityEventEntity row = row(event.id());
        assertThat(row.getSeq()).isPositive();
        assertThat(row.getOccurredAt()).isEqualTo(event.occurredAt());
        assertThat(row.getUserId()).isEqualTo("alice");
        assertThat(row.getUsernameSnapshot()).isEqualTo("Alice A.");
        assertThat(row.getEventType()).isEqualTo(UserActivityType.LOGIN);
        assertThat(row.getAction()).isEqualTo("auth.login");
        assertThat(row.getEntityType()).isEqualTo("auth_session");
        assertThat(row.getEntityId()).isEqualTo("s-1");
        assertThat(row.getEntityTitleSnapshot()).isEqualTo("Сессия входа");
        assertThat(row.getProjectId()).isEqualTo(UUID.fromString("11111111-1111-1111-1111-111111111111"));
        assertThat(row.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(row.getIp()).isEqualTo("203.0.113.42");
        assertThat(row.getUserAgent()).isEqualTo("UA/1");
        assertThat(row.getHttpMethod()).isEqualTo("POST");
        assertThat(row.getHttpPath()).isEqualTo("/api/auth/login");
        assertThat(row.getRequestId()).isEqualTo("req-1");
        assertThat(row.getStatusCode()).isEqualTo(200);
        assertThat(row.getOnBehalfOf()).isEqualTo("api_key:ci");
        assertThat(row.isScheduled()).isFalse();
        assertThat(row.getCoalesceCount()).isEqualTo(3);
        assertThat(row.getDetailsJson()).contains("\"session\":\"s-1\"").contains("\"attempt\":2");
    }

    @Test
    void eventWithoutOptionalFieldsIsStoredWithEmptyColumns() {
        UUID id = UUID.randomUUID();
        UserActivityEvent event = new UserActivityEvent(null, id, Instant.parse("2026-12-07T10:00:00Z"), "bob", "bob",
                "USER_MUTATION", "projects.update", "project", "p-1", "Проект", null, "SUCCESS", null,
                null, null, null, null, null, null, null, true, 1, null, null, null, null, null);

        store.append(List.of(event));

        UserActivityEventEntity row = row(id);
        assertThat(row.getErrorCode()).isNull();
        assertThat(row.getIp()).isNull();
        assertThat(row.getProjectId()).isNull();
        assertThat(row.getStatusCode()).isNull();
        assertThat(row.isScheduled()).isTrue();
        assertThat(row.getDetailsJson()).isNull();
    }

    @Test
    void deliveringTheSameEventTwiceKeepsTheFirstRowUnchanged() {
        UserActivityEvent first = event("alice", "auth.login");
        UserActivityEvent redelivered = new UserActivityEvent(null, first.id(), first.occurredAt(), "mallory",
                "Mallory", "LOGIN", "auth.login", null, null, null, null, "SUCCESS", null, null, null, null,
                null, null, null, null, false, 1, Map.of("tampered", true), null, null, null, null);

        store.append(List.of(first));
        store.append(List.of(redelivered, redelivered));
        store.append(List.of());

        assertThat(row(first.id()).getUserId()).isEqualTo("alice");
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM audit.user_activity_events", Long.class)).isEqualTo(1L);
    }

    @Test
    void rejectedBatchIsReportedWithoutTheSqlCommand() throws Exception {
        // база без таблицы строк журнала: цепочка на месте, а писать некуда (индекс ссылок ссылается на строки — уходит каскадом)
        try (JournalStores.Fresh unreachable = JournalStores.freshH2()) {
            unreachable.jdbc().execute("DROP TABLE audit.user_activity_events CASCADE");

            assertThatThrownBy(() -> unreachable.store().append(List.of(event("alice", "auth.login"))))
                    .isInstanceOf(IllegalStateException.class)
                    .satisfies(failure -> {
                        // текст ошибки хранилища нужен в отчёте о доставке, команда INSERT — нет
                        assertThat(failure.getMessage()).doesNotContain("INSERT INTO").doesNotContain("VALUES (?");
                        assertThat(failure.getMessage()).contains("USER_ACTIVITY_EVENTS");
                    });
        }
    }

    @Test
    void batchIsWrittenInOneGoAndKeepsItsOrder() {
        UserActivityEvent first = event("alice", "a.first");
        UserActivityEvent second = event("alice", "a.second");
        UserActivityEvent third = event("alice", "a.third");

        store.append(List.of(first, second, third));

        List<Long> sequences = jdbcTemplate.queryForList(
                "SELECT seq FROM audit.user_activity_events ORDER BY seq", Long.class);
        List<String> actions = jdbcTemplate.queryForList(
                "SELECT action FROM audit.user_activity_events ORDER BY seq", String.class);
        assertThat(sequences).hasSize(3).isSorted();
        assertThat(actions).containsExactly("a.first", "a.second", "a.third");
    }

    @Test
    void valuesLongerThanTheirColumnsAreCut() {
        UserActivityEvent event = new UserActivityEvent(null, UUID.randomUUID(), Instant.parse("2026-12-07T10:00:00Z"),
                "x".repeat(300), "y".repeat(300), "LOGIN", "a".repeat(300), "e".repeat(300), "i".repeat(300),
                "t".repeat(300), null, "SUCCESS", null, null, null, null, null, null, null, null, false, 1, null, null, null, null, null);

        store.append(List.of(event));

        UserActivityEventEntity row = row(event.id());
        assertThat(row.getUserId()).hasSize(128);
        assertThat(row.getUsernameSnapshot()).hasSize(128);
        assertThat(row.getAction()).hasSize(128);
        assertThat(row.getEntityType()).hasSize(64);
        assertThat(row.getEntityId()).hasSize(128);
        assertThat(row.getEntityTitleSnapshot()).hasSize(255);
    }

    @Test
    void appendNeverSharesTheTransactionOfTheCaller() {
        UUID failedLogin = UUID.randomUUID();
        UUID committedChange = UUID.randomUUID();
        TransactionTemplate businessTransaction = new TransactionTemplate(transactionManager);

        // неудачный вход: транзакция входа откатывается, событие о попытке — остаётся
        businessTransaction.executeWithoutResult(status -> {
            store.append(List.of(event("mallory", "auth.login", failedLogin)));
            status.setRollbackOnly();
        });
        businessTransaction.executeWithoutResult(status ->
                store.append(List.of(event("alice", "run.created", committedChange))));

        assertThat(stored(failedLogin)).isTrue();
        assertThat(stored(committedChange)).isTrue();
    }

    @Test
    void eventKeepsTheSchemaVersionOfItsContract() {
        UserActivityEvent current = event("alice", "auth.login");
        UUID newer = UUID.randomUUID();
        UserActivityEvent fromNewerContract = new UserActivityEvent(7, newer, current.occurredAt(), "bob", "Bob", "LOGIN",
                "auth.login", "auth_session", "s-2", null, null, "SUCCESS", null, null, null, null, null, null, null, null,
                false, 1, null, null, null, null, null);

        store.append(List.of(current, fromNewerContract));

        assertThat(row(current.id()).getSchemaVersion()).isEqualTo(1);
        assertThat(row(newer).getSchemaVersion()).isEqualTo(7);
    }

    /** Один идентификатор дважды в батче (два сообщения с одним {@code id} в опрошенной партии топика): строка пишется один раз. */
    @Test
    void identifierRepeatedInOneBatchIsStoredOnce() throws Exception {
        try (JournalStores.Fresh fresh = JournalStores.freshH2()) {
            UserActivityEvent twice = event("bob", "a.twice");
            UserActivityEvent repeated = event("mallory", "a.repeated", twice.id());
            UserActivityEvent last = event("carol", "a.last");

            fresh.store().append(List.of(event("alice", "a.first"), twice, repeated, last));

            List<Map<String, Object>> rows = fresh.jdbc().queryForList(
                    "SELECT user_id FROM audit.user_activity_events ORDER BY seq");
            assertThat(rows).extracting(row -> row.get("user_id")).containsExactly("alice", "bob", "carol");
        }
    }

    /**
     * Конфликт не по идентификатору (номер последовательности занят строкой, вставленной вне
     * адаптера): строка не пропадает молча — батч не записан.
     */
    @Test
    void rowSkippedByAnotherConstraintIsNotSilentlyDropped() throws Exception {
        try (JournalStores.Fresh fresh = JournalStores.freshH2()) {
            long taken = fresh.jdbc().queryForObject("SELECT nextval('audit.user_activity_event_seq') FROM (VALUES (0)) t(x)",
                    Long.class) + 1;
            fresh.jdbc().update("""
                    INSERT INTO audit.user_activity_events(id, seq, occurred_at, user_id, username_snapshot, event_type, action, result)
                    VALUES (?, ?, now(), 'oscar', 'Oscar', 'LOGIN', 'auth.login', 'SUCCESS')
                    """, UUID.randomUUID(), taken);

            assertThatThrownBy(() -> fresh.store().append(List.of(event("alice", "a.skipped"))))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(fresh.jdbc().queryForObject("SELECT count(*) FROM audit.user_activity_events WHERE user_id = 'alice'",
                    Long.class)).isZero();
        }
    }

    @Test
    void journalUsesTheDatabaseAdapterByDefault() {
        assertThat(applicationContext.getBean(UserActivityEventSink.class)).isSameAs(store);
    }

    // событие и ссылки на сущности, которые оно называет, записываются вместе: объект, проект и идентификаторы из details
    @Test
    void eventIsStoredTogetherWithTheReferencesItNames() {
        UUID gate = UUID.randomUUID();
        UserActivityEvent event = new UserActivityEvent(null, UUID.randomUUID(), Instant.parse("2026-12-07T10:15:30Z"), "alice",
                "Alice A.", "USER_MUTATION", "run.stage_changed", "run", "r-1", "Flow", PROJECT, "SUCCESS", null,
                null, null, null, null, null, null, null, false, 1,
                Map.of("gate_id", gate.toString(), "target_node_id", "build", "shown_ids", List.of("x-1")), null, null, null, null);

        store.append(List.of(event));

        assertThat(refsOf(event.id())).containsExactly(
                "gate:" + gate, "project:" + PROJECT, "run:r-1", "target_node:build");
    }

    // details — JSON: валидный JSON оборачивается туда и обратно, событие без деталей лежит пустым объектом
    // (недопустимый JSON отвергает база — на PostgreSQL); время записи ставит база и читается со строкой
    @Test
    void detailsRoundTripAsJsonAndTheStoringTimeIsSetByTheDatabase() throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();
        UserActivityEvent withDetails = new UserActivityEvent(1, UUID.randomUUID(), Instant.parse("2026-12-07T10:15:30Z"), "alice",
                "Alice A.", "LOGIN", "auth.login", "auth_session", "s-1", null, PROJECT, "SUCCESS", null,
                null, null, null, null, null, null, null, false, 1,
                Map.of("note", "a\u0000b", "nested", Map.of("k", "v")), null, null, null, null);
        UserActivityEvent withoutDetails = new UserActivityEvent(1, UUID.randomUUID(), Instant.parse("2026-12-07T10:15:31Z"), "bob",
                "Bob B.", "LOGIN", "auth.login", "auth_session", "s-2", null, null, "SUCCESS", null,
                null, null, null, null, null, null, null, false, 1, null, null, null, null, null);
        Instant before = Instant.now();

        store.append(List.of(withDetails, withoutDetails));

        UserActivityEventEntity stored = repository.findAllById(List.of(withDetails.id())).get(0);
        assertThat(json.readTree(stored.getDetailsJson())).isEqualTo(json.readTree("{\"note\":\"ab\",\"nested\":{\"k\":\"v\"}}"));
        assertThat(stored.getStoredAt()).isNotNull().isAfterOrEqualTo(before);
        assertThat(repository.findAllById(List.of(withoutDetails.id())).get(0).getDetailsJson()).isNull();
        assertThat(jdbcTemplate.queryForObject("SELECT details_json FROM audit.user_activity_events WHERE id = ?", String.class,
                withoutDetails.id())).isEqualTo("{}");
    }

    // очистка удаляет строку — ссылки уходят вместе с ней: каскадом, той же транзакцией
    @Test
    void purgedEventTakesItsReferencesAlong() {
        UserActivityEvent kept = event("alice", "a.kept");
        UserActivityEvent purged = event("bob", "a.purged");
        store.append(List.of(kept, purged));
        assertThat(refsOf(purged.id())).isNotEmpty();

        repository.deleteByIdIn(List.of(purged.id()));

        assertThat(refsOf(purged.id())).isEmpty();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM audit.user_activity_event_refs", Long.class))
                .isEqualTo(refsOf(kept.id()).size());
        assertThat(refsOf(kept.id())).containsExactly("auth_session:s-1", "project:" + PROJECT);
    }

    /**
     * Ссылка, которую база отвергает по содержимому, не оставляет своего события: строки и ссылки
     * записываются в одной транзакции — отказ ссылок откатывает батч целиком.
     */
    @Test
    void rejectedReferenceRollsBackTheEventsOfTheBatch() throws Exception {
        try (JournalStores.Fresh fresh = JournalStores.freshH2()) {
            fresh.jdbc().execute("ALTER TABLE audit.user_activity_event_refs ADD CONSTRAINT c_refs_no_mallory CHECK (entity_id <> 'mallory')");
            UserActivityEvent good = event("alice", "a.good");
            UserActivityEvent rejected = new UserActivityEvent(null, UUID.randomUUID(), Instant.parse("2026-12-07T10:15:31Z"),
                    "bob", "Bob", "USER_MUTATION",
                    "run.failed", "run", "r-1", null, null, "FAILURE", null, null, null, null, null, null, null, null,
                    false, 1, Map.of("run_id", "mallory"), null, null, null, null);

            assertThatThrownBy(() -> fresh.store().append(List.of(good, rejected)))
                    .isInstanceOf(RejectedBatchException.class)
                    .satisfies(failure -> assertThat(failure.getMessage()).doesNotContain("INSERT INTO").contains("C_REFS_NO_MALLORY"));
            assertThat(fresh.jdbc().queryForObject("SELECT count(*) FROM audit.user_activity_events", Long.class)).isZero();
            assertThat(fresh.jdbc().queryForObject("SELECT count(*) FROM audit.user_activity_event_refs", Long.class)).isZero();

            // без отвергаемой ссылки тот же батч записывается
            fresh.store().append(List.of(good));
            assertThat(fresh.jdbc().queryForObject("SELECT count(*) FROM audit.user_activity_events", Long.class)).isEqualTo(1L);
            assertThat(fresh.jdbc().queryForObject("SELECT count(*) FROM audit.user_activity_event_refs", Long.class)).isEqualTo(2L);
        }
    }

    // индекса ссылок в базе нет (схема не доведена до audit-007): событие без ссылок не остаётся, батч не записан
    @Test
    void missingReferenceIndexRejectsTheBatchWithoutLeavingTheEvent() throws Exception {
        try (JournalStores.Fresh fresh = JournalStores.freshH2()) {
            fresh.jdbc().execute("DROP TABLE audit.user_activity_event_refs");

            assertThatThrownBy(() -> fresh.store().append(List.of(event("alice", "a.no-index"))))
                    .isInstanceOf(IllegalStateException.class)
                    .isNotInstanceOf(RejectedBatchException.class);

            assertThat(fresh.jdbc().queryForObject("SELECT count(*) FROM audit.user_activity_events", Long.class)).isZero();
        }
    }

    private List<String> refsOf(UUID id) {
        return jdbcTemplate.queryForList("SELECT r.entity_type || ':' || r.entity_id FROM audit.user_activity_event_refs r"
                + " JOIN audit.user_activity_events e ON e.seq = r.seq WHERE e.id = ? ORDER BY r.entity_type, r.entity_id",
                String.class, id);
    }

    private static UserActivityEvent event(String userId, String action) {
        return event(userId, action, UUID.randomUUID());
    }

    private static UserActivityEvent event(String userId, String action, UUID id) {
        return new UserActivityEvent(null, id, Instant.parse("2026-12-07T10:15:30Z"), userId, "Alice A.", "LOGIN",
                action, "auth_session", "s-1", "Сессия входа",
                UUID.fromString("11111111-1111-1111-1111-111111111111"), "SUCCESS", null,
                "203.0.113.42", "UA/1", "POST", "/api/auth/login", "req-1", 200, "api_key:ci", false, 3,
                Map.of("session", "s-1", "attempt", 2), null, null, null, null);
    }
}
