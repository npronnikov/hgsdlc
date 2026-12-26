package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.adapters.persistence.useractivity.JdbcUserActivityStore;
import ru.hgd.sdlc.application.useractivity.model.UserActivityEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Версия схемы — у каждой строки своя: список и выгрузка отдают версию, которой строка записана,
 * а не ту, с которой работает данный экземпляр. Запись другой версии приходит из топика.
 * <p>
 * Читает аудитор: версия схемы — служебный столбец строки, и администратору без роли аудитора,
 * которому приходят одни поля факта записи, она не видна.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class UserActivitySchemaVersionIntegrationTest {

    private static final String FROM_NEWER_CONTRACT = "auth.login_from_newer_contract";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private JdbcUserActivityStore store;
    @Autowired
    private UserActivityWriter writer;
    @Autowired
    private UserActivityRepository activityRepository;
    @Autowired
    private RequestMappingHandlerAdapter handlerAdapter;
    @Autowired
    @Qualifier("applicationTaskExecutor")
    private AsyncTaskExecutor applicationTaskExecutor;
    /** Потоковые ответы: тело пишет нить, запущенная после выхода нити запроса из цепочки фильтров. */
    private StreamingResponses streaming;

    @BeforeEach
    void streamingResponses() {
        streaming = StreamingResponses.install(handlerAdapter, applicationTaskExecutor);
    }


    @BeforeEach
    void clearJournal() throws InterruptedException {
        // события входа предыдущего класса с общим контекстом дописываются после его ответа: пока очередь
        // не пуста, они ложатся в уже очищенную таблицу и попадают в список этого теста
        UUID probe = JournalProbe.enqueue(writer);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!JournalProbe.written(activityRepository, probe) || writer.pendingCount() != 0) {
            if (System.nanoTime() >= deadline) {
                fail("the writer did not drain the journal within 10s");
            }
            Thread.sleep(20);
        }
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
    }

    @Test
    void listAndExportReportTheSchemaVersionOfEachRow() throws Exception {
        String auditor = auditorToken();
        // запись, прочитанная из топика: её написал экземпляр с контрактом седьмой версии
        store.append(List.of(contract(7, FROM_NEWER_CONTRACT), contract(1, "auth.login_from_topic")));

        String list = mockMvc.perform(get("/api/user-activity?types=LOGIN").header("Authorization", "Bearer " + auditor))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode items = objectMapper.readTree(list).path("data").path("items");
        // строка входа пишется асинхронным писателем после коммита: список перечитывается, пока её нет
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!hasLoginRow(items) && System.nanoTime() < deadline) {
            Thread.sleep(50);
            list = mockMvc.perform(get("/api/user-activity?types=LOGIN").header("Authorization", "Bearer " + auditor))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
            items = objectMapper.readTree(list).path("data").path("items");
        }
        assertThat(items).hasSize(3);
        assertThat(row(items, FROM_NEWER_CONTRACT).path("schema_version").asInt()).isEqualTo(7);
        assertThat(row(items, "auth.login_from_topic").path("schema_version").asInt()).isEqualTo(1);
        // строка, записанная этим экземпляром по настоящему запросу, — с версией его контракта
        assertThat(row(items, "auth.login").path("schema_version").asInt()).isEqualTo(UserActivityEvent.SCHEMA_VERSION);

        // выгрузка потоковая: тело собирается, пока пишется поток ответа — ждём его окончания
        MvcResult opened = streaming.open(mockMvc, get("/api/user-activity/export?types=LOGIN")
                .header("Authorization", "Bearer " + auditor));
        streaming.write(mockMvc, opened);
        String csv = opened.getResponse().getContentAsString(StandardCharsets.UTF_8);
        List<String> lines = csv.lines().skip(1).toList();
        assertThat(lines).hasSize(3);
        assertThat(lines.stream().filter(line -> line.contains(FROM_NEWER_CONTRACT))).singleElement()
                .satisfies(line -> assertThat(line).endsWith(";7"));
        assertThat(lines.stream().filter(line -> !line.contains(FROM_NEWER_CONTRACT)).toList())
                .allSatisfy(line -> assertThat(line).endsWith(";1"));
    }

    private static boolean hasLoginRow(JsonNode items) {
        for (JsonNode item : items) {
            if ("auth.login".equals(item.path("action").asText())) {
                return true;
            }
        }
        return false;
    }

    private static JsonNode row(JsonNode items, String action) {
        for (JsonNode item : items) {
            if (action.equals(item.path("action").asText())) {
                return item;
            }
        }
        throw new AssertionError("row not found: " + action);
    }

    /** Токен аудитора тестового профиля: версия схемы строки видна только ему. */
    private String auditorToken() {
        return JournalAuditor.token(getClass(), mockMvc, () -> {
            try {
                return login();
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        });
    }

    private String login() throws Exception {
        String body = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", JournalAuditor.USERNAME,
                                "password", JournalAuditor.PASSWORD))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).path("data").path("token").asText();
    }

    private static UserActivityEvent contract(int schemaVersion, String action) {
        return new UserActivityEvent(schemaVersion, UUID.randomUUID(), Instant.parse("2026-12-07T10:15:30Z"), "alice",
                "Alice", "LOGIN", action, "auth_session", "s-1", null, null, "SUCCESS", null, null, null, null, null,
                null, null, null, false, 1, null, null, null, null, null);
    }
}
