package ru.hgd.sdlc.useractivity;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityChain;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.application.useractivity.service.UserActivityCleanupJob;
import ru.hgd.sdlc.application.useractivity.service.UserActivityIntegrityService;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Целостность строк журнала на настоящей схеме и конвейере запроса: строки связаны в цепочку,
 * её сверка видит изменение и удаление строки, очистка не разрывает цепочку, параллельные
 * экземпляры пишут в одну цепочку, а плановая проверка оставляет след в самом журнале.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class UserActivityIntegrityIntegrationTest {

    private static final long AWAIT_TIMEOUT_SECONDS = 6;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private JdbcUserActivityStore store;
    @Autowired
    private JdbcUserActivityChain chain;
    @Autowired
    private UserActivityRepository repository;
    @Autowired
    private UserActivityIntegrityService integrityService;
    @Autowired
    private UserActivityWriter writer;
    @Autowired
    private UserActivityCleanupJob cleanupJob;

    @BeforeEach
    void resetChain() throws InterruptedException {
        // события предыдущего теста дописываются в очередь после ответа: ждём, пока она опустеет
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (writer.pendingCount() > 0 && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        // пустая цепочка: другие тесты оставляют голову на удалённой строке, а проверка — границу сверки
        emptyChain();
    }

    private void emptyChain() {
        jdbcTemplate.update("DELETE FROM user_activity_events");
        jdbcTemplate.update("DELETE FROM user_activity_chain_gaps");
        jdbcTemplate.update("UPDATE user_activity_chain_head SET last_hash = NULL, last_seq = NULL, head_hash = NULL, "
                + "verified_seq = NULL");
    }

    /**
     * События, записанные после ответа, уже в цепочке: дальше её состояние определено. Очередь
     * пуста ещё в тот момент, когда нить записи несёт последний батч, — поэтому ждём и того,
     * что число строк перестало расти.
     */
    private void awaitIdle() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        long rows = jdbcTemplate.queryForObject("SELECT count(*) FROM user_activity_events", Long.class);
        for (int calm = 0; calm < 4 && System.nanoTime() < deadline; Thread.sleep(50)) {
            long current = jdbcTemplate.queryForObject("SELECT count(*) FROM user_activity_events", Long.class);
            calm = writer.pendingCount() == 0 && current == rows ? calm + 1 : 0;
            rows = current;
        }
        assertThat(writer.pendingCount()).as("the writer queue is drained").isZero();
    }

    private static List<String> kinds(JsonNode report) {
        List<String> kinds = new ArrayList<>();
        for (JsonNode problem : report.path("problems")) {
            kinds.add(problem.path("kind").asText());
        }
        return kinds;
    }

    @Test
    void rowsWrittenByRequestsAndByTheStoreFormOneChainThatVerifiesIntact() throws Exception {
        String admin = login("admin", "admin");
        UserActivityEvent second = event("bob", "a.second");
        UserActivityEvent third = event("carol", "a.third");
        store.append(List.of(second, third));

        JsonNode report = integrity(admin);

        assertThat(report.path("applicable").asBoolean()).isTrue();
        assertThat(report.path("algorithm").asText()).isEqualTo("sha256");
        assertThat(report.path("intact").asBoolean()).isTrue();
        // вход по запросу и две записи адаптера — три строки одной цепочки
        assertThat(report.path("verified_rows").asLong()).isEqualTo(3);
        // чтение самой проверки записывается уже после ответа и в отчёт не входит
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT seq, prev_hash, row_hash FROM user_activity_events WHERE action <> 'user_activity.integrity' ORDER BY seq");
        assertThat(rows).hasSize(3);
        assertThat(rows.get(0).get("prev_hash")).isNull();
        assertThat(rows.get(1).get("prev_hash")).isEqualTo(rows.get(0).get("row_hash"));
        assertThat(rows.get(2).get("prev_hash")).isEqualTo(rows.get(1).get("row_hash"));
        assertThat(report.path("from_seq").asLong()).isEqualTo(((Number) rows.get(0).get("seq")).longValue());
        assertThat(report.path("until_seq").asLong()).isEqualTo(((Number) rows.get(2).get("seq")).longValue());
        assertThat(report.path("removed_rows").asLong()).isZero();
        assertThat(report.path("unchained_rows").asLong()).isZero();
        assertThat(report.path("problem_count").asLong()).isZero();
        assertThat(report.path("problems")).isEmpty();
        // голова называет последнюю строку: ею стало чтение самой проверки, записанное после ответа
        // и продолжившее цепочку за третьей строкой
        assertThat(jdbcTemplate.queryForObject("SELECT last_hash FROM user_activity_chain_head", String.class))
                .isEqualTo(jdbcTemplate.queryForObject(
                        "SELECT row_hash FROM user_activity_events ORDER BY seq DESC LIMIT 1", String.class));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT prev_hash FROM user_activity_events WHERE action = 'user_activity.integrity'", String.class))
                .isEqualTo(rows.get(2).get("row_hash"));

        // обращение к проверке записано как чтение журнала
        awaitEvent(UserActivityType.JOURNAL_ACCESSED, "user_activity.integrity", 1);
    }

    @Test
    void rowChangedInTheDatabaseIsReportedAndTheScheduledCheckLeavesATrace() throws Exception {
        String admin = login("admin", "admin");
        store.append(List.of(event("bob", "a.second"), event("carol", "a.third")));
        long changed = seqOf("bob");
        long verifiedBefore = 3;
        jdbcTemplate.update("UPDATE user_activity_events SET user_id = 'mallory', result = 'DENIED' WHERE user_id = 'bob'");

        JsonNode report = integrity(admin);

        assertThat(report.path("intact").asBoolean()).isFalse();
        assertThat(report.path("problem_count").asLong()).isEqualTo(1);
        assertThat(report.path("problems")).hasSize(1);
        assertThat(report.path("problems").get(0).path("seq").asLong()).isEqualTo(changed);
        assertThat(report.path("problems").get(0).path("kind").asText()).isEqualTo("modified");
        // строка изменена, но на месте: связи с соседями целы; вход и вторая запись сверены
        assertThat(report.path("verified_rows").asLong()).isEqualTo(verifiedBefore);

        Logger logger = (Logger) LoggerFactory.getLogger(UserActivityIntegrityService.class);
        ListAppender<ILoggingEvent> errors = new ListAppender<>();
        errors.start();
        logger.addAppender(errors);
        try {
            integrityService.check();
        } finally {
            logger.detachAppender(errors);
            errors.stop();
        }
        assertThat(errors.list).extracting(ILoggingEvent::getFormattedMessage)
                .anySatisfy(line -> assertThat(line)
                        .contains("user_activity_integrity_failed")
                        .contains("seqs=[" + changed + "]"));
        awaitEvent(UserActivityType.JOURNAL_INTEGRITY_FAILED, "journal.integrity_failed", 1);
        UserActivityEventEntity trace = events(UserActivityType.JOURNAL_INTEGRITY_FAILED).get(0);
        assertThat(trace.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(trace.getUserId()).isEqualTo("system");
        assertThat(trace.getErrorCode()).isEqualTo("modified");
        assertThat(trace.getErrorMessage()).contains("modified at seq " + changed);
        JsonNode details = objectMapper.readTree(trace.getDetailsJson());
        assertThat(details.path("problems").asLong()).isEqualTo(1);
        assertThat(details.path("seqs").get(0).asLong()).isEqualTo(changed);
        assertThat(details.path("kinds").get(0).asText()).isEqualTo("modified");
        assertThat(details.path("first").path("seq").asLong()).isEqualTo(changed);
        // событие о нарушении — тоже строка цепочки, и она не закрывает само нарушение
        assertThat(chain.verify().intact()).isFalse();
    }

    @Test
    void rowDeletedWithoutATraceBreaksTheChainAndATailLossIsSeenByTheHead() throws Exception {
        String admin = login("admin", "admin");
        awaitIdle();
        store.append(List.of(event("bob", "a.middle"), event("carol", "a.tail")));
        // удалён хвост — последняя строка и всё, что записалось после неё; отметок нет
        jdbcTemplate.update("DELETE FROM user_activity_events WHERE seq >= ?", seqOf("carol"));

        JsonNode report = integrity(admin);

        // удалённая последняя строка: цепочка не доходит до головы
        assertThat(report.path("intact").asBoolean()).isFalse();
        assertThat(report.path("problems").get(0).path("kind").asText()).isEqualTo("head");

        awaitIdle();
        jdbcTemplate.update("DELETE FROM user_activity_events WHERE user_id = 'bob'");
        jdbcTemplate.update("DELETE FROM user_activity_events WHERE user_id = 'admin'");

        store.append(List.of(event("dave", "a.after-missing")));
        JsonNode gap = integrity(admin);
        // строка после удалённой ссылается на хеш, которого больше нет ни в строках, ни в отметках
        assertThat(gap.path("intact").asBoolean()).isFalse();
        assertThat(gap.path("problems").get(0).path("kind").asText()).isEqualTo("link");
    }

    /**
     * Усечённый хвост с откатанной головой: последняя строка удалена, голова названа на предыдущую.
     * Подпись головы не сходится, а конец цепочки откатился за границу последней успешной проверки.
     */
    @Test
    void tailCutWithTheHeadRolledBackIsReported() throws Exception {
        String admin = login("admin", "admin");
        awaitIdle();
        store.append(List.of(event("bob", "a.middle"), event("carol", "a.tail")));
        assertThat(integrity(admin).path("intact").asBoolean()).isTrue();
        awaitIdle();

        jdbcTemplate.update("DELETE FROM user_activity_events WHERE seq >= ?", seqOf("carol"));
        jdbcTemplate.update("UPDATE user_activity_chain_head SET last_hash = "
                + "(SELECT row_hash FROM user_activity_events WHERE user_id = 'bob')");

        JsonNode report = integrity(admin);
        assertThat(report.path("intact").asBoolean()).as(report.toString()).isFalse();
        assertThat(kinds(report)).contains("head", "truncated");
        assertThat(report.path("verified_rows").asLong()).isEqualTo(2);
        // плановая проверка оставляет след и об этом нарушении
        awaitIdle();
        integrityService.check();
        awaitEvent(UserActivityType.JOURNAL_INTEGRITY_FAILED, "journal.integrity_failed", 1);
    }

    /** Очищенный журнал с обнулённой головой: цепочка не начинается заново — она оборвалась там, где её видели. */
    @Test
    void emptiedJournalWithAResetHeadIsReportedAsTruncated() throws Exception {
        String admin = login("admin", "admin");
        awaitIdle();
        store.append(List.of(event("bob", "a.second")));
        assertThat(integrity(admin).path("intact").asBoolean()).isTrue();
        awaitIdle();

        jdbcTemplate.update("DELETE FROM user_activity_events");
        jdbcTemplate.update("UPDATE user_activity_chain_head SET last_hash = NULL");

        JsonNode report = integrity(admin);
        assertThat(report.path("intact").asBoolean()).as(report.toString()).isFalse();
        assertThat(report.path("verified_rows").asLong()).isZero();
        assertThat(kinds(report)).contains("head", "truncated");
    }

    /** Строка без хеша после начала цепочки: её писал не адаптер записи, а в ленте она как настоящая. */
    @Test
    void forgedRowWithoutAHashAfterTheChainStartedIsAProblem() throws Exception {
        String admin = login("admin", "admin");
        awaitIdle();
        UUID forged = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO user_activity_events (id, occurred_at, user_id, username_snapshot, event_type, action, result, ip, user_agent)
                VALUES (?, now(), 'admin', 'admin', 'LOGIN', 'auth.login', 'SUCCESS', '198.51.100.78', 'forged')
                """, forged);
        long forgedSeq = jdbcTemplate.queryForObject("SELECT seq FROM user_activity_events WHERE id = ?", Long.class, forged);

        JsonNode report = integrity(admin);

        assertThat(report.path("unchained_rows").asLong()).isEqualTo(1);
        assertThat(report.path("intact").asBoolean()).as(report.toString()).isFalse();
        assertThat(report.path("problems")).anySatisfy(problem -> {
            assertThat(problem.path("kind").asText()).isEqualTo("unhashed");
            assertThat(problem.path("seq").asLong()).isEqualTo(forgedSeq);
        });
    }

    /**
     * Строка с правдоподобным хешем в конце и голова, передвинутая на неё: голова не подтверждена
     * подписью, хеш строки — её содержимым.
     */
    @Test
    void forgedRowWithAMadeUpHashAtTheEndIsReported() throws Exception {
        String admin = login("admin", "admin");
        awaitIdle();
        String madeUp = "S:" + "a".repeat(64);
        UUID forged = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO user_activity_events (id, occurred_at, user_id, username_snapshot, event_type, action, result,
                                                  ip, user_agent, prev_hash, row_hash)
                VALUES (?, now(), 'admin', 'admin', 'LOGIN', 'auth.login', 'SUCCESS', '198.51.100.78', 'forged',
                        (SELECT last_hash FROM user_activity_chain_head), ?)
                """, forged, madeUp);
        long forgedSeq = jdbcTemplate.queryForObject("SELECT seq FROM user_activity_events WHERE id = ?", Long.class, forged);
        jdbcTemplate.update("UPDATE user_activity_chain_head SET last_hash = ?, last_seq = ?", madeUp, forgedSeq);

        JsonNode report = integrity(admin);

        assertThat(report.path("intact").asBoolean()).as(report.toString()).isFalse();
        assertThat(kinds(report)).contains("head", "modified");
        assertThat(report.path("verified_rows").asLong()).isEqualTo(2);
    }

    @Test
    void rowsRemovedByCleanupKeepTheChainIntactThroughMarks() throws Exception {
        String admin = login("admin", "admin");
        UserActivityEvent first = event("bob", "a.first");
        UserActivityEvent middle = event("carol", "a.middle");
        UserActivityEvent last = event("dave", "a.last");
        store.append(List.of(first, middle, last));
        String removedHash = (String) jdbcTemplate.queryForList(
                "SELECT row_hash FROM user_activity_events WHERE id = ?", middle.id()).get(0).get("row_hash");

        repository.deleteByIdIn(List.of(first.id(), middle.id()));

        JsonNode report = integrity(admin);
        assertThat(report.path("intact").asBoolean()).isTrue();
        // вход, первая удалённая и последняя строка: сверены вход и последняя, две удалённые закрыты отметками
        assertThat(report.path("verified_rows").asLong()).isEqualTo(2);
        assertThat(report.path("removed_rows").asLong()).isEqualTo(2);
        assertThat(report.path("from_seq").asLong()).isEqualTo(seqOf("admin"));
        assertThat(jdbcTemplate.queryForList("SELECT row_hash FROM user_activity_chain_gaps", String.class))
                .contains(removedHash);
        // цепочка продолжается от головы: новые строки следуют за удалёнными
        // между удалением и новой записью журнал читали — чтение тоже строка цепочки
        store.append(List.of(event("erin", "a.after-cleanup")));
        assertThat(integrity(admin).path("intact").asBoolean()).isTrue();
        // новая строка продолжает цепочку за строкой, записанной непосредственно перед ней
        assertThat(jdbcTemplate.queryForObject(
                "SELECT prev_hash FROM user_activity_events WHERE user_id = 'erin'", String.class))
                .isEqualTo(jdbcTemplate.queryForObject("""
                        SELECT row_hash FROM user_activity_events
                        WHERE seq < (SELECT seq FROM user_activity_events WHERE user_id = 'erin')
                        ORDER BY seq DESC LIMIT 1
                        """, String.class))
                .isNotEqualTo(removedHash);
    }

    /**
     * Очистка удаляет первую строку цепочки — у неё нет предшественника. Удаление с отметкой
     * не падает на пустом предшественнике: категория очищается, цепочка через отметку сходится.
     */
    @Test
    void cleanupDeletesTheFirstRowOfTheChainWhereThePredecessorIsEmpty() throws Exception {
        String admin = login("admin", "admin");
        awaitIdle();
        store.append(List.of(event("bob", "a.second")));
        UUID first = jdbcTemplate.queryForObject("SELECT id FROM user_activity_events ORDER BY seq LIMIT 1", UUID.class);
        assertThat(jdbcTemplate.queryForObject("SELECT prev_hash FROM user_activity_events WHERE id = ?", String.class, first))
                .as("the first row of the chain has no predecessor").isNull();
        jdbcTemplate.update("UPDATE user_activity_events SET occurred_at = ? WHERE id = ?",
                java.sql.Timestamp.from(Instant.now().minus(java.time.Duration.ofDays(400))), first);

        cleanupJob.cleanup();

        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM user_activity_events WHERE id = ?", Long.class, first))
                .isZero();
        JsonNode report = integrity(admin);
        assertThat(report.path("intact").asBoolean()).as(report.toString()).isTrue();
        assertThat(report.path("removed_rows").asLong()).isGreaterThanOrEqualTo(1);
        awaitEvent(UserActivityType.JOURNAL_PURGED, "journal.purged", 1);
    }

    @Test
    void markOfARemovedRowCannotBeForged() throws Exception {
        String admin = login("admin", "admin");
        UserActivityEvent only = event("bob", "a.only");
        store.append(List.of(only));
        repository.deleteByIdIn(List.of(only.id()));
        assertThat(integrity(admin).path("intact").asBoolean()).isTrue();

        // подделанная отметка: чужой хеш с правильным видом
        jdbcTemplate.update("UPDATE user_activity_chain_gaps SET prev_hash = ?", "S:" + "a".repeat(64));

        JsonNode report = integrity(admin);
        assertThat(report.path("intact").asBoolean()).isFalse();
        // отметка перестала следовать за своей строкой, и подпись больше не сходится
        assertThat(report.path("problems")).extracting(problem -> problem.path("kind").asText())
                .contains("link", "marker");
    }

    @Test
    void writersOnSeveralThreadsBuildOneChain() throws Exception {
        String admin = login("admin", "admin");
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<?>> writers = new ArrayList<>();
            for (int thread = 0; thread < 8; thread++) {
                String user = "user" + thread;
                writers.add(pool.submit(() -> {
                    for (int i = 0; i < 5; i++) {
                        store.append(List.of(event(user, "a." + i)));
                    }
                }));
            }
            for (Future<?> writer : writers) {
                writer.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        JsonNode report = integrity(admin);
        assertThat(report.path("intact").asBoolean()).as(report.toString()).isTrue();
        // сорок записей из восьми нитей и вход администратора
        assertThat(report.path("verified_rows").asLong()).isEqualTo(41);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM user_activity_events WHERE action <> 'user_activity.integrity'",
                Long.class)).isEqualTo(41);
        assertThat(jdbcTemplate.queryForObject("SELECT count(DISTINCT seq) FROM user_activity_events WHERE action <> 'user_activity.integrity'",
                Long.class)).isEqualTo(41);
    }

    @Test
    void integrityCheckIsForAdministratorsOnly() throws Exception {
        String admin = login("admin", "admin");
        String auditorName = "auditor" + UUID.randomUUID().toString().substring(0, 8);
        mockMvc.perform(post("/api/admin/users").header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", auditorName, "display_name", "Auditor",
                                "password", "password123", "global_role", "AUDITOR"))))
                .andExpect(status().isCreated());
        String auditor = login(auditorName, "password123");
        String member = login("test", "test");

        mockMvc.perform(get("/api/user-activity/integrity").header("Authorization", "Bearer " + auditor))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/user-activity/integrity").header("Authorization", "Bearer " + member))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/user-activity/integrity")).andExpect(status().isUnauthorized());

        awaitEvent(UserActivityType.ACCESS_DENIED, null, 2);
        assertThat(events(UserActivityType.ACCESS_DENIED)).extracting(UserActivityEventEntity::getErrorCode)
                .containsOnly("access_denied_role");
        assertThat(events(UserActivityType.ACCESS_DENIED)).extracting(UserActivityEventEntity::getUserId)
                .containsExactlyInAnyOrder(auditorName, "test");
        // отказ не прочитал журнал: проверки не было
        assertThat(events(UserActivityType.JOURNAL_ACCESSED)).isEmpty();
    }

    @Test
    void chainCheckIsNotSwitchedOffWithItsCategory() throws Exception {
        String admin = login("admin", "admin");
        store.append(List.of(event("bob", "a.second")));
        jdbcTemplate.update("UPDATE user_activity_events SET user_id = 'mallory' WHERE user_id = 'bob'");
        mockMvc.perform(patch("/api/settings/user-activity/export").header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andExpect(status().isOk());

        integrityService.check();

        awaitEvent(UserActivityType.JOURNAL_INTEGRITY_FAILED, "journal.integrity_failed", 1);
    }

    @Test
    void rowsWrittenBeforeTheChainStayOutsideItAndTheChainStartsLater() throws Exception {
        // строка, записанная до появления цепочки: без хешей и раньше первой строки цепочки
        jdbcTemplate.update("""
                INSERT INTO user_activity_events(id, occurred_at, user_id, username_snapshot, event_type, action, result)
                VALUES (?, now(), 'legacy', 'Legacy', 'LOGIN', 'auth.login', 'SUCCESS')
                """, UUID.randomUUID());
        String admin = login("admin", "admin");
        awaitIdle();
        store.append(List.of(event("bob", "a.chained")));

        JsonNode report = integrity(admin);

        assertThat(report.path("intact").asBoolean()).as(report.toString()).isTrue();
        assertThat(report.path("verified_rows").asLong()).isEqualTo(2);
        assertThat(report.path("unchained_rows").asLong()).isEqualTo(1);
        assertThat(report.path("from_seq").asLong()).isEqualTo(seqOf("admin"));
    }

    private JsonNode integrity(String token) throws Exception {
        String body = mockMvc.perform(get("/api/user-activity/integrity").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode report = objectMapper.readTree(body).path("data");
        assertThat(report.path("checked_at").asText()).isNotBlank();
        return report;
    }

    /** Номер первой строки пользователя: чтение проверки дописывает от имени администратора ещё одну. */
    private long seqOf(String user) {
        return jdbcTemplate.queryForObject("SELECT min(seq) FROM user_activity_events WHERE user_id = ?", Long.class, user);
    }

    private String login(String username, String password) throws Exception {
        String body = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", username, "password", password))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(body).path("data").path("token").asText();
    }

    private static UserActivityEvent event(String userId, String action) {
        return new UserActivityEvent(null, UUID.randomUUID(), Instant.parse("2026-12-07T10:15:30Z"), userId, userId, "LOGIN",
                action, "auth_session", "s-1", null, null, "SUCCESS", null, "203.0.113.42", null, "POST", "/api/auth/login",
                "req-1", 200, null, false, 1, Map.of("session", "s-1"), null, null, null, null);
    }

    private List<UserActivityEventEntity> events(UserActivityType type) {
        return repository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
    }

    private void awaitEvent(UserActivityType type, String action, int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            long count = events(type).stream().filter(event -> action == null || action.equals(event.getAction())).count();
            if (count >= expected) {
                return;
            }
            Thread.sleep(50);
        }
        fail("fewer than " + expected + " " + type + " " + action + " events; found "
                + events(type).stream().map(event -> event.getAction() + "/" + event.getUserId()).toList());
    }
}
