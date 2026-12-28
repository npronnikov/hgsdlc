package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityArchivePort;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.application.useractivity.service.UserActivityCleanupJob;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;

/** Архив на настоящей схеме и конвейере записи: очистка кладёт истёкшие строки в пакет с описью SHA-256. */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class JournalArchiveIntegrationTest {

    private static final long AWAIT_TIMEOUT_SECONDS = 6;
    /** Старше максимального срока хранения (3650 дней): порция истекает при любых настройках категории. */
    private static final Instant EXPIRED = Instant.parse("2015-01-10T10:00:00Z");

    @TempDir
    static Path archiveDirectory;

    @DynamicPropertySource
    static void archive(DynamicPropertyRegistry registry) {
        registry.add("user-audit.archive-dir", () -> archiveDirectory.toString());
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcUserActivityStore store;
    @Autowired
    private UserActivityRepository repository;
    @Autowired
    private UserActivityArchivePort archive;
    @Autowired
    private UserActivityCleanupJob cleanupJob;
    @Autowired
    private UserActivityWriter writer;

    @Test
    void cleanupArchivesExpiredRowsWithAPlainSha256Manifest() throws Exception {
        emptyJournal();
        UserActivityEvent older = event("alice", EXPIRED);
        UserActivityEvent newer = event("bob", EXPIRED.plusSeconds(3_600));
        store.append(List.of(event("baseline", Instant.now()), older, newer));
        storedLongAgo(older, newer);
        awaitIdle();

        cleanupJob.cleanup();

        assertThat(loginsLeft()).extracting(UserActivityEventEntity::getUserId).containsExactly("baseline");
        UserActivityEventEntity archivedEvent = awaitEvents(UserActivityType.JOURNAL_ARCHIVED).get(0);
        JsonNode archivedDetails = objectMapper.readTree(archivedEvent.getDetailsJson());
        assertThat(archivedDetails.path("rows").asInt()).isEqualTo(2);
        String batchId = archivedDetails.path("batch_id").asText();
        String checksum = archivedDetails.path("checksum").asText();
        assertThat(checksum).matches("[0-9a-f]{64}");
        assertThat(archivedDetails.path("bytes").asLong()).isPositive();
        assertThat(archivedDetails.has("algorithm")).isFalse();
        // очистка называет копию и пакет, в котором она лежит
        UserActivityEventEntity purged = awaitEvents(UserActivityType.JOURNAL_PURGED).get(0);
        JsonNode purgedDetails = objectMapper.readTree(purged.getDetailsJson());
        assertThat(purgedDetails.path("archive").asText()).isEqualTo("file");
        assertThat(purgedDetails.path("batch_id").asText()).isEqualTo(batchId);
        assertThat(purgedDetails.path("reason").asText()).isEqualTo("retention");

        // пакет — записи контракта событий; опись — сумма SHA-256 его содержимого в формате sha256sum
        Path body = archiveDirectory.resolve("user-activity-" + batchId + ".ndjson");
        byte[] bytes = Files.readAllBytes(body);
        List<String> lines = Files.readAllLines(body, StandardCharsets.UTF_8);
        assertThat(lines).hasSize(2);
        assertThat(lines.get(0)).contains("\"user_id\":\"alice\"").doesNotContain("row_hash");
        assertThat(lines.get(1)).contains("\"user_id\":\"bob\"");
        assertThat(checksum).isEqualTo(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
        assertThat(Files.readString(archiveDirectory.resolve("user-activity-" + batchId + ".sha256")))
                .isEqualTo(checksum + "  user-activity-" + batchId + ".ndjson\n");
        // после очистки журнал продолжает записываться
        store.append(List.of(event("erin", Instant.now())));
        // выборка журнала — от нового к старому
        assertThat(loginsLeft()).extracting(UserActivityEventEntity::getUserId).containsExactly("erin", "baseline");
    }

    /** Контекст общий: пустой журнал — от предыдущего теста не остаётся строк. */
    private void emptyJournal() throws InterruptedException {
        awaitIdle();
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
    }

    /** Время записи строки ставит база (сейчас), а срок хранения считают от него: истёкшим строкам нужно прошлое. */
    private void storedLongAgo(UserActivityEvent... events) {
        for (UserActivityEvent event : events) {
            jdbcTemplate.update("UPDATE audit.user_activity_events SET stored_at = ? WHERE id = ?",
                    OffsetDateTime.ofInstant(event.occurredAt(), ZoneOffset.UTC), event.id());
        }
    }

    private void awaitIdle() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        // очередь пуста ещё в тот момент, когда нить записи несёт последний батч: спокойствие нужно подряд
        for (int calm = 0; calm < 4 && System.nanoTime() < deadline; Thread.sleep(50)) {
            calm = writer.pendingCount() == 0 ? calm + 1 : 0;
        }
        assertThat(writer.pendingCount()).as("the writer queue is drained").isZero();
    }

    private List<UserActivityEventEntity> loginsLeft() {
        return repository.findEvents(new UserActivityEventFilter(
                null, List.of("LOGIN"), null, null, null, null, null, null, null, null, null), 100);
    }

    private List<UserActivityEventEntity> events(UserActivityType type) {
        return repository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 100);
    }

    private List<UserActivityEventEntity> awaitEvents(UserActivityType type) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            List<UserActivityEventEntity> events = events(type);
            if (!events.isEmpty()) {
                awaitIdle();
                return events(type);
            }
            Thread.sleep(50);
        }
        fail("no " + type + " events within " + AWAIT_TIMEOUT_SECONDS + "s");
        return List.of();
    }

    private static UserActivityEvent event(String userId, Instant occurredAt) {
        return new UserActivityEvent(null, UUID.randomUUID(), occurredAt, userId, userId, "LOGIN",
                "auth.login", "auth_session", "s-" + userId, null, null, "SUCCESS", null, "203.0.113.42", null, "POST",
                "/api/auth/login", "req-1", 200, null, false, 1, Map.of("session", "s-" + userId), null, null, null, null);
    }
}
