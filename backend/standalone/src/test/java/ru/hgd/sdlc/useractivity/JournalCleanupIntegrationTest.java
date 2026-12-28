package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.adapters.persistence.useractivity.AuditStore;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityRepository;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.PurgedRows;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.application.useractivity.service.UserActivityCleanupJob;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Очистка журнала на настоящей схеме и конвейере записи: событие об удалении сообщает число строк
 * и их период и без архива, удаление описывает порцию одним запросом, а не принятое
 * хранилищем событие об удалении ждёт в очереди писателя и дописывается, когда оно снова принимает.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
// MockMvc сценарию не нужен: контекст общий с остальными сценариями на отказ хранилища журнала
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(FaultyJournalStore.Configuration.class)
class JournalCleanupIntegrationTest {

    private static final long AWAIT_TIMEOUT_SECONDS = 6;
    /** Старше максимального срока хранения (3650 дней): порция истекает при любых настройках категории. */
    private static final Instant EXPIRED = Instant.parse("2015-01-10T10:00:00Z");

    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private FaultyJournalStore store;
    @Autowired
    private UserActivityRepository repository;
    @Autowired
    private AuditStore auditStore;
    @Autowired
    private UserActivityCleanupJob cleanupJob;
    @Autowired
    private UserActivityWriter writer;

    /** Граница номеров строк на начало теста: ждущие помощники считают только строки с большим номером. */
    private long seqFloor;

    @BeforeEach
    void emptyJournal() throws InterruptedException {
        // события предыдущего теста дописываются в очередь после ответа: ждём, пока очередь пуста
        // и число строк перестало расти, иначе они ложатся в уже очищенную таблицу
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        long rows = jdbcTemplate.queryForObject("SELECT count(*) FROM audit.user_activity_events", Long.class);
        for (int calm = 0; calm < 4 && System.nanoTime() < deadline; Thread.sleep(50)) {
            long current = jdbcTemplate.queryForObject("SELECT count(*) FROM audit.user_activity_events", Long.class);
            calm = writer.pendingCount() == 0 && current == rows ? calm + 1 : 0;
            rows = current;
        }
        assertThat(writer.pendingCount()).as("the writer queue is drained").isZero();
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
        seqFloor = 0;
    }

    @AfterEach
    void storeAcceptsEventsAgain() {
        store.acceptEverything();
    }

    @Test
    void purgeEventNamesTheDeletedRowsAndTheirPeriodWithoutAnArchive() throws Exception {
        UserActivityEvent older = event("alice", EXPIRED);
        UserActivityEvent newer = event("bob", EXPIRED.plusSeconds(3_600));
        store.append(List.of(baseline(), older, newer));
        storedLongAgo(older, newer);

        cleanupJob.cleanup();

        // архив не задан; вне профиля prod удаление без копии разрешено по умолчанию — удалены две старые строки
        assertThat(loginsLeft()).extracting(UserActivityEventEntity::getUserId).containsExactly("baseline");
        // событие об удалении уходит в журнал после коммита удаления — отдельной транзакцией писателя
        List<UserActivityEventEntity> purges = awaitEvents("JOURNAL_PURGED");
        assertThat(purges).hasSize(1);
        JsonNode details = objectMapper.readTree(purges.get(0).getDetailsJson());
        assertThat(details.path("category").asText()).isEqualTo("auth");
        assertThat(details.path("reason").asText()).isEqualTo("retention");
        assertThat(details.path("rows").asInt()).isEqualTo(2);
        assertThat(details.path("oldest").asText()).isEqualTo(older.occurredAt().toString());
        assertThat(details.path("newest").asText()).isEqualTo(newer.occurredAt().toString());
        // копии удалённых строк нет — событие очистки говорит это прямо, не оставляя догадываться по отсутствию
        // соседнего события архивации; событие архивации здесь и не писалось
        assertThat(details.path("archive").asText()).isEqualTo("none");
        assertThat(details.has("batch_id")).isFalse();
        assertThat(eventsOf("JOURNAL_ARCHIVED")).isEmpty();
        // задачу запускает планировщик, объект её работы — сам журнал
        assertThat(purges.get(0).isScheduled()).isTrue();
        assertThat(purges.get(0).getEntityId()).isEqualTo("user_activity");
        assertThat(details.path("trigger").asText()).isEqualTo("schedule");
    }

    @Test
    void deletionDescribesThePortionWithOneAggregateQuery() {
        UserActivityEvent older = event("alice", EXPIRED);
        UserActivityEvent newer = event("bob", EXPIRED.plusSeconds(3_600));
        store.append(List.of(baseline(), older, newer));
        storedLongAgo(older, newer);

        // тот же репозиторий: соединения записи для чтения, фоновой работы — для удаления
        PurgedRows purged = new JdbcUserActivityRepository(auditStore.jdbc(), auditStore.maintenance(),
                auditStore.maintenanceTransactions()).deleteByIdIn(List.of(older.id(), newer.id()));

        assertThat(purged.rows()).isEqualTo(2);
        assertThat(purged.oldest()).isEqualTo(older.occurredAt());
        assertThat(purged.newest()).isEqualTo(newer.occurredAt());
        assertThat(loginsLeft()).extracting(UserActivityEventEntity::getUserId).containsExactly("baseline");
    }

    @Test
    void purgeEventRejectedByTheStoreIsWrittenOnceTheStoreAcceptsIt() throws Exception {
        UserActivityEvent older = event("alice", EXPIRED);
        UserActivityEvent newer = event("bob", EXPIRED.plusSeconds(3_600));
        store.append(List.of(baseline(), older, newer));
        storedLongAgo(older, newer);
        store.rejectBatchesContaining("journal.purged");

        // нить задачи ждёт записи durable-события не дольше предела; здесь предел короткий: проверяются удалённые
        // строки и событие об удалении, а длительность ожидания — делом модуля (UserActivityWriterTest)
            cleanupJob.cleanup();

        // удаление не зависит от приёмки события: строк нет
        assertThat(loginsLeft()).extracting(UserActivityEventEntity::getUserId).containsExactly("baseline");
        // писатель уже пытался записать событие и ждёт хранилища
        awaitDeliveryFailing();
        assertThat(eventsOf("JOURNAL_PURGED")).isEmpty();

        // хранилище снова принимает события: событие об удалении дописано
        store.acceptEverything();
        JournalProbe.enqueue(writer);
        assertThat(awaitEvents("JOURNAL_PURGED")).hasSize(1);
    }

    /** Писатель уже отвергнут хранилищем: событие ждёт повтора. */
    private void awaitDeliveryFailing() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (!writer.deliveryFailing()) {
            if (System.nanoTime() >= deadline) {
                fail("the writer did not attempt the queued events");
            }
            Thread.sleep(20);
        }
    }

    private List<UserActivityEventEntity> awaitEvents(String type) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            // строка прежнего теста не может удовлетворить ожидание: считаются только строки после границы
            List<UserActivityEventEntity> events = eventsOf(type).stream()
                    .filter(event -> event.getSeq() > seqFloor).toList();
            if (!events.isEmpty()) {
                return events;
            }
            Thread.sleep(50);
        }
        fail("no " + type + " events within " + AWAIT_TIMEOUT_SECONDS + "s");
        return List.of();
    }

    /** Свежая строка впереди удаляемых: остаётся на месте, а удаляются только старые. */
    private static UserActivityEvent baseline() {
        return event("baseline", Instant.now());
    }

    /** Время записи строки ставит база (сейчас), а срок хранения считают от него: истёкшим строкам нужно прошлое. */
    private void storedLongAgo(UserActivityEvent... events) {
        for (UserActivityEvent event : events) {
            jdbcTemplate.update("UPDATE audit.user_activity_events SET stored_at = ? WHERE id = ?",
                    OffsetDateTime.ofInstant(event.occurredAt(), ZoneOffset.UTC), event.id());
        }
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
