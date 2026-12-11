package ru.hgd.sdlc.useractivity;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.adapters.persistence.useractivity.UserActivityJpaRepository;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityEventSink;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Адаптер записи событий в базу на настоящей схеме журнала (H2, Liquibase): событие контракта,
 * записанное адаптером, читается журналом; повтор записи не меняет строку; доказательное событие
 * разделяет транзакцию с бизнес-операцией.
 */
@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
class JdbcUserActivityStoreIntegrationTest {

    @Autowired
    private JdbcUserActivityStore store;
    @Autowired
    private UserActivityJpaRepository repository;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private ApplicationContext applicationContext;

    @BeforeEach
    void clearJournal() {
        jdbcTemplate.update("DELETE FROM user_activity_events");
    }

    @Test
    void appendedEventIsReadBackByTheJournalWithEveryField() {
        UserActivityEvent event = event("alice", "auth.login");

        store.append(List.of(event));

        UserActivityEventEntity row = repository.findById(event.id()).orElseThrow();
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

        UserActivityEventEntity row = repository.findById(id).orElseThrow();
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

        assertThat(repository.findById(first.id()).orElseThrow().getUserId()).isEqualTo("alice");
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM user_activity_events", Long.class)).isEqualTo(1L);
    }

    @Test
    void rejectedBatchIsReportedWithoutTheSqlCommand() {
        // пустая база: таблицы журнала в ней нет
        EmbeddedDatabase empty = new EmbeddedDatabaseBuilder().generateUniqueName(true).setType(EmbeddedDatabaseType.H2)
                .build();
        try {
            JdbcUserActivityStore unreachable =
                    new JdbcUserActivityStore(new JdbcTemplate(empty), new DataSourceTransactionManager(empty));

            assertThatThrownBy(() -> unreachable.append(List.of(event("alice", "auth.login"))))
                    .isInstanceOf(IllegalStateException.class)
                    .satisfies(failure -> {
                        // текст ошибки хранилища нужен в отчёте о доставке, команда INSERT — нет
                        assertThat(failure.getMessage()).doesNotContain("INSERT INTO").doesNotContain("VALUES (?");
                        assertThat(failure.getMessage()).contains("USER_ACTIVITY_EVENTS");
                    });
        } finally {
            empty.shutdown();
        }
    }

    @Test
    void batchIsWrittenInOneGoAndKeepsItsOrder() {
        UserActivityEvent first = event("alice", "a.first");
        UserActivityEvent second = event("alice", "a.second");
        UserActivityEvent third = event("alice", "a.third");

        store.append(List.of(first, second, third));

        List<Long> sequences = jdbcTemplate.queryForList(
                "SELECT seq FROM user_activity_events ORDER BY seq", Long.class);
        List<String> actions = jdbcTemplate.queryForList(
                "SELECT action FROM user_activity_events ORDER BY seq", String.class);
        assertThat(sequences).hasSize(3).isSorted();
        assertThat(actions).containsExactly("a.first", "a.second", "a.third");
    }

    @Test
    void valuesLongerThanTheirColumnsAreCut() {
        UserActivityEvent event = new UserActivityEvent(null, UUID.randomUUID(), Instant.parse("2026-12-07T10:00:00Z"),
                "x".repeat(300), "y".repeat(300), "LOGIN", "a".repeat(300), "e".repeat(300), "i".repeat(300),
                "t".repeat(300), null, "SUCCESS", null, null, null, null, null, null, null, null, false, 1, null, null, null, null, null);

        store.append(List.of(event));

        UserActivityEventEntity row = repository.findById(event.id()).orElseThrow();
        assertThat(row.getUserId()).hasSize(128);
        assertThat(row.getUsernameSnapshot()).hasSize(128);
        assertThat(row.getAction()).hasSize(128);
        assertThat(row.getEntityType()).hasSize(64);
        assertThat(row.getEntityId()).hasSize(128);
        assertThat(row.getEntityTitleSnapshot()).hasSize(255);
    }

    @Test
    void proofEventSharesTheTransactionOfTheBusinessOperation() {
        UUID rolledBack = UUID.randomUUID();
        UUID committed = UUID.randomUUID();
        TransactionTemplate businessTransaction = new TransactionTemplate(transactionManager);

        assertThat(store.joinsTransaction()).isTrue();
        businessTransaction.executeWithoutResult(status -> {
            store.appendInCallerTransaction(List.of(event("alice", "auth.login", rolledBack)));
            status.setRollbackOnly();
        });
        businessTransaction.executeWithoutResult(status ->
                store.appendInCallerTransaction(List.of(event("alice", "auth.login", committed))));

        // операции нет — и события нет; операция есть — событие закоммичено вместе с ней
        assertThat(repository.findById(rolledBack)).isEmpty();
        assertThat(repository.findById(committed)).isPresent();
    }

    @Test
    void ordinaryWriteSurvivesTheRollbackOfTheCallingTransaction() {
        UUID failedLogin = UUID.randomUUID();
        TransactionTemplate loginTransaction = new TransactionTemplate(transactionManager);

        // неудачный вход: транзакция входа откатывается, событие о попытке — остаётся
        loginTransaction.executeWithoutResult(status -> {
            store.append(List.of(event("mallory", "auth.login", failedLogin)));
            status.setRollbackOnly();
        });

        assertThat(repository.findById(failedLogin)).isPresent();
    }

    @Test
    void journalUsesTheDatabaseAdapterByDefault() {
        assertThat(applicationContext.getBean(UserActivityEventSink.class)).isSameAs(store);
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
