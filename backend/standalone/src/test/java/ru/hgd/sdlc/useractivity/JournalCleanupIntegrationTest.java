package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.adapters.persistence.useractivity.UserActivityJpaRepository;
import ru.hgd.sdlc.adapters.persistence.useractivity.UserActivityRepositoryImpl;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.PurgedRows;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.application.useractivity.service.UserActivityCleanupJob;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

/**
 * Очистка журнала на настоящей схеме и конвейере записи: событие об удалении сообщает число строк
 * и их период и без архива, удаление без цепочки описывает порцию одним запросом, а не принятое
 * хранилищем событие об удалении откатывает удаление.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
class JournalCleanupIntegrationTest {

    private static final long AWAIT_TIMEOUT_SECONDS = 6;
    /** Старше максимального срока хранения (3650 дней): порция истекает при любых настройках категории. */
    private static final Instant EXPIRED = Instant.parse("2015-01-10T10:00:00Z");

    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private ObjectMapper objectMapper;
    @SpyBean
    private JdbcUserActivityStore store;
    @Autowired
    private UserActivityRepository repository;
    @Autowired
    private UserActivityJpaRepository jpaRepository;
    @Autowired
    private UserActivityCleanupJob cleanupJob;
    @Autowired
    private UserActivityWriter writer;

    @BeforeEach
    void emptyJournal() throws InterruptedException {
        // события предыдущего теста дописываются в очередь после ответа: ждём, пока она опустеет
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (writer.pendingCount() > 0 && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        jdbcTemplate.update("DELETE FROM user_activity_events");
        jdbcTemplate.update("DELETE FROM user_activity_chain_gaps");
        jdbcTemplate.update("UPDATE user_activity_chain_head SET last_hash = NULL");
    }

    @AfterEach
    void storeAcceptsEventsAgain() {
        reset(store);
    }

    @Test
    void purgeEventNamesTheDeletedRowsAndTheirPeriodWithoutAnArchive() throws Exception {
        UserActivityEvent older = event("alice", EXPIRED);
        UserActivityEvent newer = event("bob", EXPIRED.plusSeconds(3_600));
        store.append(List.of(baseline(), older, newer));

        cleanupJob.cleanup();

        // архив не задан (умолчание поставки): удалены две старые строки, свежая осталась
        assertThat(loginsLeft()).extracting(UserActivityEventEntity::getUserId).containsExactly("baseline");
        List<UserActivityEventEntity> purges = eventsOf("JOURNAL_PURGED");
        assertThat(purges).hasSize(1);
        JsonNode details = objectMapper.readTree(purges.get(0).getDetailsJson());
        assertThat(details.path("category").asText()).isEqualTo("auth");
        assertThat(details.path("reason").asText()).isEqualTo("retention");
        assertThat(details.path("rows").asInt()).isEqualTo(2);
        assertThat(details.path("oldest").asText()).isEqualTo(older.occurredAt().toString());
        assertThat(details.path("newest").asText()).isEqualTo(newer.occurredAt().toString());
    }

    @Test
    void deletionWithoutTheChainDescribesThePortionWithOneAggregateQuery() {
        UserActivityEvent older = event("alice", EXPIRED);
        UserActivityEvent newer = event("bob", EXPIRED.plusSeconds(3_600));
        store.append(List.of(baseline(), older, newer));

        PurgedRows purged = new UserActivityRepositoryImpl(jpaRepository)
                .deleteByIdIn(List.of(older.id(), newer.id()));

        assertThat(purged.rows()).isEqualTo(2);
        assertThat(purged.oldest()).isEqualTo(older.occurredAt());
        assertThat(purged.newest()).isEqualTo(newer.occurredAt());
        assertThat(loginsLeft()).extracting(UserActivityEventEntity::getUserId).containsExactly("baseline");
    }

    @Test
    void rejectedPurgeEventKeepsTheRowsInTheJournalUntilTheStoreAcceptsIt() {
        UserActivityEvent older = event("alice", EXPIRED);
        UserActivityEvent newer = event("bob", EXPIRED.plusSeconds(3_600));
        store.append(List.of(baseline(), older, newer));
        doAnswer(invocation -> {
            List<UserActivityEvent> events = invocation.getArgument(0);
            if ("journal.purged".equals(events.get(0).action())) {
                throw new DataAccessResourceFailureException("journal store is down");
            }
            return invocation.callRealMethod();
        }).when(store).appendInCallerTransaction(any());

        cleanupJob.cleanup();

        // удаление откатилось вместе с событием: строки на месте, отметок и события нет
        assertThat(loginsLeft()).extracting(UserActivityEventEntity::getUserId).containsExactly("baseline", "bob", "alice");
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM user_activity_chain_gaps", Long.class)).isZero();
        assertThat(eventsOf("JOURNAL_PURGED")).isEmpty();

        // хранилище снова принимает события: следующий проход удаляет те же строки и описывает удаление
        reset(store);
        cleanupJob.cleanup();
        assertThat(loginsLeft()).extracting(UserActivityEventEntity::getUserId).containsExactly("baseline");
        assertThat(eventsOf("JOURNAL_PURGED")).hasSize(1);
    }

    /** Свежая строка впереди удаляемых: остаётся первой строкой цепочки, а удаляются только старые. */
    private static UserActivityEvent baseline() {
        return event("baseline", Instant.now());
    }

    private List<UserActivityEventEntity> loginsLeft() {
        return repository.findEvents(new UserActivityEventFilter(
                null, List.of("LOGIN"), null, null, null, null, null, null, null, null, null), 100);
    }

    private List<UserActivityEventEntity> eventsOf(String type) {
        return repository.findEvents(new UserActivityEventFilter(
                null, List.of(type), null, null, null, null, null, null, null, null, null), 100);
    }

    private static UserActivityEvent event(String userId, Instant occurredAt) {
        return new UserActivityEvent(null, UUID.randomUUID(), occurredAt, userId, userId, "LOGIN",
                "auth.login", "auth_session", "s-" + userId, null, null, "SUCCESS", null, "203.0.113.42", null, "POST",
                "/api/auth/login", "req-1", 200, null, false, 1, Map.of("session", "s-" + userId), null, null, null, null);
    }
}
