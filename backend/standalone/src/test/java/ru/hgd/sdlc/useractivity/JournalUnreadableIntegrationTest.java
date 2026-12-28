package ru.hgd.sdlc.useractivity;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.InvalidDataAccessResourceUsageException;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Журнал не читается (таблица недоступна): страница должна узнать, сколько событий ждёт хранилища.
 * Сводка отвечает 200 со счётчиками записи и признаком неизвестных счётчиков, список и выгрузка —
 * отказом 503 с кодом журнала, а не внутренней ошибкой.
 * <p>
 * Нечитаемость задаётся обычными обёртками портов чтения ({@link UnreadableJournal}), а не шпионами Mockito.
 */
@ExtendWith(OutputCaptureExtension.class)
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(JournalUnreadableIntegrationTest.UnreadableJournal.class)
class JournalUnreadableIntegrationTest {

    private static final String LOGIN_BODY = "{\"username\":\"admin\",\"password\":\"admin\"}";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private UserActivityWriter writer;
    @Autowired
    private UserActivityRepository activityRepository;

    @AfterEach
    void journalReadsAgain() {
        UnreadableJournal.unreadable.set(false);
    }

    @Test
    void summaryDegradesWhileListAndExportAnswer503WithTheJournalCode(CapturedOutput output) throws Exception {
        String token = adminToken();
        // вход и его событие дописаны до запроса: ничего не приходит в очередь между ответом и проверкой,
        // и число ждущих в ответе равно числу ждущих писателя
        UUID probe = JournalProbe.enqueue(writer);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(JournalProbe.written(activityRepository, probe)).isTrue());
        UnreadableJournal.unreadable.set(true);
        long pending = writer.pendingCount();

        JsonNode summary = data(mockMvc.perform(get("/api/user-activity/summary")
                .header("Authorization", "Bearer " + token)).andExpect(status().isOk()).andReturn());
        // счётчики неизвестны — это сказано явно, нулями не прикидывается, а сами поля отсутствуют
        assertThat(summary.path("counts_available").asBoolean()).isFalse();
        assertThat(summary.has("total_24h")).isFalse();
        assertThat(summary.has("failed_logins_24h")).isFalse();
        assertThat(summary.has("disabled_categories")).isFalse();
        assertThat(summary.path("categories").isArray()).isTrue();
        assertThat(summary.path("categories")).isEmpty();
        // состояние доставки — из памяти писателя
        assertThat(summary.path("failed_writes").asLong()).isEqualTo(writer.failedCount());
        assertThat(summary.path("lost_writes").asLong()).isEqualTo(writer.lostCount());
        assertThat(summary.path("pending_writes").asLong()).isEqualTo(pending);

        for (String path : new String[]{"/api/user-activity", "/api/user-activity/export"}) {
            JsonNode body = objectMapper.readTree(mockMvc.perform(get(path).header("Authorization", "Bearer " + token))
                    .andExpect(status().isServiceUnavailable()).andReturn().getResponse().getContentAsString());
            assertThat(body.path("error").path("code").asText()).as(path).isEqualTo("audit_journal_unavailable");
            assertThat(body.path("error").path("message").asText()).isEqualTo(
                    "The activity journal is unavailable and cannot be read. Try again later.");
        }
        // отказ хранилища — не внутренняя ошибка: без стектрейса на каждое чтение
        assertThat(output).doesNotContain("request_failed error_code=internal_error");
    }

    @Test
    void readableJournalAnswersAsBefore() throws Exception {
        String token = adminToken();

        JsonNode summary = data(mockMvc.perform(get("/api/user-activity/summary")
                .header("Authorization", "Bearer " + token)).andExpect(status().isOk()).andReturn());
        assertThat(summary.path("counts_available").asBoolean()).isTrue();
        assertThat(summary.path("total_24h").isNumber()).isTrue();
        mockMvc.perform(get("/api/user-activity").header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        mockMvc.perform(get("/api/user-activity/export").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
    }

    private JsonNode data(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    private String adminToken() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN_BODY))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("token").asText();
    }

    /** Обёртка впереди настоящего порта чтения журнала: пока включён флаг, чтение событий отвечает ошибкой хранилища. */
    @TestConfiguration
    static class UnreadableJournal {

        static final String UNREADABLE = "Table \"audit.user_activity_events\" not found";
        static final AtomicBoolean unreadable = new AtomicBoolean(false);

        @Bean
        @Primary
        UserActivityRepository unreadableActivityRepository(
                @Qualifier("userActivityRepository") UserActivityRepository journal) {
            return new UnreadableRepository(journal);
        }
    }

    private static InvalidDataAccessResourceUsageException unreadable() {
        return new InvalidDataAccessResourceUsageException(UnreadableJournal.UNREADABLE);
    }

    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    private static final class UnreadableRepository implements UserActivityRepository {
        private final UserActivityRepository journal;

        @Override
        public List<UserActivityEventEntity> findEvents(UserActivityEventFilter filter, int limit) {
            if (UnreadableJournal.unreadable.get()) {
                throw unreadable();
            }
            return journal.findEvents(filter, limit);
        }

        @Override
        public List<UserActivityEventEntity> findEvents(UserActivityEventFilter filter, int offset, int limit) {
            if (UnreadableJournal.unreadable.get()) {
                throw unreadable();
            }
            return journal.findEvents(filter, offset, limit);
        }

        @Override
        public long countEvents(UserActivityEventFilter filter) {
            if (UnreadableJournal.unreadable.get()) {
                throw unreadable();
            }
            return journal.countEvents(filter);
        }

        @Override
        public List<UUID> findExpiredIds(Collection<UserActivityType> eventTypes, Instant before, int limit) {
            return journal.findExpiredIds(eventTypes, before, limit);
        }

        @Override
        public List<UserActivityEventEntity> findAllById(Collection<UUID> ids) {
            return journal.findAllById(ids);
        }

        @Override
        public List<UUID> findOldestIds(Instant before, int limit) {
            return journal.findOldestIds(before, limit);
        }

        @Override
        public long countAll() {
            return journal.countAll();
        }

        @Override
        public PurgedRows deleteByIdIn(Collection<UUID> ids) {
            return journal.deleteByIdIn(ids);
        }
    }

}
