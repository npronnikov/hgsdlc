package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.ServletException;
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
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Открытие журнала приложения неоператором: строка журнала действий называет тот код ответа,
 * который получил клиент, каким бы ни был Accept у запроса.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AppLogStreamJournalIntegrationTest {

    private static final long AWAIT_TIMEOUT_SECONDS = 6;
    private static final String DEFAULT_TEAM_ID = "00000000-0000-0000-0000-000000000001";
    private static final String PASSWORD = "password123";
    private static final String STREAM = "/api/app-logs/stream";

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
    @Autowired
    private UserActivityWriter writer;
    /** Пользователь, которому отказано в открытии журнала приложения: отказы считаются только по нему. */
    private String deniedUser;

    @BeforeEach
    void resetJournal() throws InterruptedException {
        // Классы, шедшие раньше в этом же контексте, могут оставить в очереди писателя последние события;
        // очередь пуста ещё в тот момент, когда нить записи несёт последний батч, поэтому спокойствие нужно подряд
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        for (int calm = 0; calm < 4 && System.nanoTime() < deadline; Thread.sleep(50)) {
            calm = writer.pendingCount() == 0 ? calm + 1 : 0;
        }
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'");
        eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
    }

    @Test
    void denialIsJournaledWithTheStatusTheClientGotWhateverTheAcceptIs() throws Exception {
        String adminToken = adminToken();
        String username = newUser(adminToken);
        deniedUser = username;
        String token = login(username, PASSWORD);

        // тип не ограничен: отказ доходит до обработчика и отвечает 403
        mockMvc.perform(get(STREAM).header("Authorization", "Bearer " + token)).andExpect(status().isForbidden());
        awaitDenials(1);
        assertThat(newestDenial().getStatusCode()).isEqualTo(403);

        // Accept: text/event-stream — тело отказа клиенту не подходит, исключение уходит в контейнер,
        // и клиент получает 500 (в MockMvc контейнера нет — исключение доходит до теста)
        assertThatThrownBy(() -> mockMvc.perform(get(STREAM).header("Authorization", "Bearer " + token)
                .accept(MediaType.TEXT_EVENT_STREAM))).isInstanceOf(ServletException.class);
        awaitDenials(2);
        assertThat(newestDenial().getStatusCode()).isEqualTo(500);

        // Accept: application/json — маршрут с запросом не сопоставляется, обработчика нет
        MvcResult notAcceptable = mockMvc.perform(get(STREAM).header("Authorization", "Bearer " + token)
                .accept(MediaType.APPLICATION_JSON)).andReturn();
        awaitDenials(3);
        assertThat(notAcceptable.getResponse().getStatus()).isGreaterThanOrEqualTo(400);
        assertThat(newestDenial().getStatusCode()).isEqualTo(notAcceptable.getResponse().getStatus());

        assertThat(denials()).hasSize(3).allSatisfy(event -> {
            assertThat(event.getAction()).isEqualTo("app_logs.stream.get");
            assertThat(event.getUserId()).isEqualTo(username);
            assertThat(event.getResult()).isEqualTo(ActivityResult.DENIED);
            assertThat(event.getErrorMessage()).isNull();
            assertThat(event.getDetailsJson()).contains("\"required_role\":\"ADMIN, FLOW_CONFIGURATOR\"");
        });
    }

    // ---------- helpers ----------

    private String adminToken() throws Exception {
        return login("admin", "admin");
    }

    private String login(String username, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", username, "password", password))))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("token").asText();
    }

    private String newUser(String adminToken) throws Exception {
        String username = "al" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("display_name", "App Log Reader");
        body.put("password", PASSWORD);
        body.put("team_role", "DEV");
        body.put("team_id", DEFAULT_TEAM_ID);
        mockMvc.perform(post("/api/admin/users").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated());
        return username;
    }

    /** Отказы в доступе, записанные на пользователя теста: тип события общий для всех точек отказа. */
    private List<UserActivityEventEntity> denials() {
        return activityRepository.findEvents(new UserActivityEventFilter(
                deniedUser, List.of(UserActivityType.ACCESS_DENIED.name()), null, null, null, null, null, null, null, null, null), 500);
    }

    /** Самое свежее событие отказа: журнал читается от нового к старому. */
    private UserActivityEventEntity newestDenial() {
        return denials().get(0);
    }

    private void awaitDenials(int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (denials().size() >= expected) {
                return;
            }
            Thread.sleep(50);
        }
        fail("fewer than " + expected + " denials within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + denials().stream().map(event -> event.getAction() + "/" + event.getStatusCode()).toList());
    }
}
