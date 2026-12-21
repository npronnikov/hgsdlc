package ru.hgd.sdlc.useractivity;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Маршруты, появившиеся после базовой таблицы журнала — первичная настройка, состояние рабочих
 * узлов, расписание системных задач — идут через настоящую цепочку и оставляют строки того же
 * вида, что и остальные маршруты: чтение состояния — просмотр раздела администрирования,
 * сохранение первичной настройки — изменение настроек платформы. Команды рабочим узлам в
 * контексте теста не зарегистрированы (их контроллеры включаются режимом исполнения воркера);
 * настоящий конвейер для них собран в UserActivityHttpInterceptorTest.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PlatformOperationRoutesJournalIntegrationTest {

    private static final long AWAIT_TIMEOUT_SECONDS = 6;
    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private UserActivityRepository activityRepository;
    @Autowired
    private ApplicationEventPublisher eventPublisher;

    @BeforeEach
    void resetJournal() {
        jdbcTemplate.update("DELETE FROM user_activity_events");
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'");
        eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
    }

    @Test
    void defaultModelOfTheFirstRunSetupIsASettingsChangeEvenWhenRejected() throws Exception {
        String token = adminToken();

        mockMvc.perform(json(put("/api/settings/first-run/model"), token).content("{\"model_id\":\"model-x\"}"))
                .andExpect(status().is4xxClientError());

        UserActivityEventEntity event = awaitEvent(UserActivityType.ADMIN_SETTINGS_CHANGED,
                "settings.first_run.model.update", 1).get(0);
        assertThat(event.getEntityType()).isEqualTo("system_settings");
        assertThat(event.getEntityId()).isEqualTo("first-run");
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
    }

    @Test
    void workerAndJobStateAreReadAsAdministrationSections() throws Exception {
        String token = adminToken();
        mockMvc.perform(json(patch("/api/settings/user-activity/user-view"), token).content("{\"enabled\":true}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/runtime/server-state/workers").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        // окно метрик — не шире недели: час истории достаточно
        // на мастере метрики читаются для конкретного рабочего узла; окно привязано к текущему времени
        Instant hourAgo = Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
        mockMvc.perform(get("/api/runtime/server-state/metrics").param("worker_id", "worker_solo")
                        .param("from", hourAgo.minus(1, ChronoUnit.HOURS).toString()).param("to", hourAgo.toString())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/settings/jobs").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/settings/first-run").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());

        awaitEvent(UserActivityType.USER_VIEW, "settings.first_run.get", 1);
        List<UserActivityEventEntity> views = eventsOf(UserActivityType.USER_VIEW);
        assertThat(views).extracting(UserActivityEventEntity::getAction)
                .containsExactlyInAnyOrder("runtime.server_state.workers.get", "runtime.server_state.metrics.get",
                        "settings.jobs.get", "settings.first_run.get");
        for (UserActivityEventEntity view : views) {
            assertThat(view.getUserId()).isEqualTo("admin");
            assertThat(view.getEntityType()).isEqualTo("admin_section");
            assertThat(view.getResult()).isEqualTo(ActivityResult.SUCCESS);
        }
        assertThat(objectMapper.readTree(views.stream()
                .filter(view -> view.getAction().equals("settings.jobs.get")).findFirst().orElseThrow().getDetailsJson())
                .path("section").asText()).isEqualTo("jobs");
        assertThat(objectMapper.readTree(views.stream()
                .filter(view -> view.getAction().equals("runtime.server_state.workers.get")).findFirst().orElseThrow()
                .getDetailsJson()).path("section").asText()).isEqualTo("workers");
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder builder, String token) {
        return builder.header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON);
    }

    private String adminToken() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "admin", "password", "admin"))))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("token").asText();
    }

    private List<UserActivityEventEntity> awaitEvent(UserActivityType type, String action, int expected)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            List<UserActivityEventEntity> found = eventsOf(type).stream()
                    .filter(event -> action.equals(event.getAction())).toList();
            if (found.size() >= expected) {
                return found;
            }
            Thread.sleep(50);
        }
        fail("no " + type + " " + action + " events within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + eventsOf(type).stream().map(event -> event.getAction()).toList());
        return List.of();
    }

    private List<UserActivityEventEntity> eventsOf(UserActivityType type) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
    }
}
