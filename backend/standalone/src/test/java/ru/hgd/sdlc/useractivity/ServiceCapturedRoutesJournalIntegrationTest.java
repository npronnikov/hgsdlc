package ru.hgd.sdlc.useractivity;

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
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Маршруты, успех на которых записывает служба, — здесь проверяется, что неудача на них
 * тоже оставляет строку, и что строка говорит то же, что получил клиент.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ServiceCapturedRoutesJournalIntegrationTest {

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
    @Autowired
    private ProjectRepository projectRepository;

    @BeforeEach
    void resetJournal() {
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'");
        eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
    }

    @Test
    void failedExternalGateAdapterOperationsAreJournaledLikeOtherFailedMutations() throws Exception {
        String adminToken = adminToken();
        UUID projectId = newProject();
        String adapters = "/api/projects/" + projectId + "/external-gates/adapters";

        // 400: тип провайдера не поддерживается; секрет из отклонённого тела не должен попасть в журнал
        int rejected = send(post(adapters), adminToken, "{\"providerType\":\"no-such-provider\",\"displayName\":\"x\","
                + "\"configYaml\":\"connection: {}\",\"secretInput\":\"canary-secret-value\",\"activate\":false,"
                + "\"completion_mode\":\"polling\"}");
        // 404: адаптера нет
        int missing = send(put(adapters + "/missing@1"), adminToken,
                "{\"displayName\":\"x\",\"configYaml\":\"connection: {}\",\"completion_mode\":\"polling\"}");
        mockMvc.perform(post(adapters + "/missing@1/callback-token/rotate").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().is4xxClientError()).andReturn();

        awaitCount(UserActivityType.USER_MUTATION, 3);
        UserActivityEventEntity created = latest("projects.external_gates.adapters.create");
        assertThat(created.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(created.getStatusCode()).isEqualTo(rejected);
        assertThat(created.getErrorCode()).isEqualTo("validation_error");
        // текст ошибки называет причину; вид провайдера — введённое значение, но не секрет
        assertThat(created.getErrorMessage()).isNull();
        assertThat(created.getEntityType()).isEqualTo("external_gate_adapter");
        assertThat(created.getProjectId()).isEqualTo(projectId);
        assertThat(created.getUserId()).isEqualTo("admin");
        assertThat(String.valueOf(created.getDetailsJson())).doesNotContain("canary-secret-value");
        UserActivityEventEntity updated = latest("projects.external_gates.adapters.update");
        assertThat(updated.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(updated.getStatusCode()).isEqualTo(missing);
        assertThat(updated.getEntityId()).isEqualTo("missing@1");
        // ротация названа сама: неудачный запрос не называется созданием того, что не появилось
        UserActivityEventEntity rotated = latest("projects.external_gates.adapters.callback_token.rotate");
        assertThat(rotated.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(rotated.getEntityId()).isEqualTo("missing@1");
        assertThat(rotated.getStatusCode()).isGreaterThanOrEqualTo(400);
    }

    // отказ создания ключа пишет перехватчик — одна строка на запрос, служба журнал не знает
    @Test
    void rejectedApiKeyCreationIsJournaledOnceByTheInterceptor() throws Exception {
        String adminToken = adminToken();
        // срок в прошлом: проверка службы отклоняет запрос
        String rejected = "{\"name\":\"ci\",\"expires_at\":\"" + Instant.now().minusSeconds(3600) + "\","
                + "\"allowed_project_ids\":[\"" + UUID.randomUUID() + "\"]}";

        send(post("/api/settings/api-keys"), adminToken, rejected);
        awaitCount(UserActivityType.ADMIN_SETTINGS_CHANGED, 1);

        List<UserActivityEventEntity> keys = eventsOf(UserActivityType.ADMIN_SETTINGS_CHANGED);
        assertThat(keys).extracting(UserActivityEventEntity::getAction).containsExactly("settings.api_keys.create");
        assertThat(keys.get(0).getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(keys.get(0).getStatusCode()).isGreaterThanOrEqualTo(400);
        assertThat(keys.get(0).getErrorMessage()).isNull();
        assertThat(keys.get(0).getUserId()).isEqualTo("admin");
        Thread.sleep(700);
        assertThat(eventsOf(UserActivityType.ADMIN_SETTINGS_CHANGED)).hasSize(1);
        assertThat(eventsOf(UserActivityType.USER_MUTATION)).isEmpty();

        // отказ до службы: тело не разбирается — тоже одна строка перехватчика
        mockMvc.perform(json(post("/api/settings/api-keys"), adminToken)
                        .content("{\"name\":\"k\",\"allowed_project_ids\":["))
                .andExpect(status().isBadRequest());
        awaitCount(UserActivityType.ADMIN_SETTINGS_CHANGED, 2);
        // журнал читается от нового к старому: первая строка — последний запрос
        UserActivityEventEntity unreadable = eventsOf(UserActivityType.ADMIN_SETTINGS_CHANGED).get(0);
        assertThat(unreadable.getAction()).isEqualTo("settings.api_keys.create");
        assertThat(unreadable.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(unreadable.getStatusCode()).isEqualTo(400);
        assertThat(eventsOf(UserActivityType.ADMIN_SETTINGS_CHANGED)).hasSize(2);
    }

    // ---------- helpers ----------

    private UUID newProject() {
        UUID projectId = UUID.randomUUID();
        Instant now = Instant.now();
        projectRepository.save(Project.builder().id(projectId).name("Routes " + projectId).description("unchanged")
                .teamId(Project.DEFAULT_TEAM_ID).status(ProjectStatus.ACTIVE).createdAt(now).updatedAt(now).build());
        return projectId;
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder builder, String token) {
        return builder.header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON);
    }

    /** Отправляет запрос и возвращает код состояния ответа. */
    private int send(MockHttpServletRequestBuilder builder, String token, String body) throws Exception {
        MvcResult result = mockMvc.perform(json(builder, token).content(body)).andExpect(status().is4xxClientError())
                .andReturn();
        return result.getResponse().getStatus();
    }

    private String adminToken() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "admin", "password", "admin"))))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("token").asText();
    }

    private List<UserActivityEventEntity> eventsOf(UserActivityType type) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
    }

    /** Самое свежее событие изменения с таким действием: журнал читается от нового к старому. */
    private UserActivityEventEntity latest(String action) {
        return eventsOf(UserActivityType.USER_MUTATION).stream().filter(event -> action.equals(event.getAction()))
                .findFirst().orElseThrow(() -> new AssertionError("event not found: " + action + " in "
                        + eventsOf(UserActivityType.USER_MUTATION).stream().map(event -> event.getAction()).toList()));
    }

    private void awaitCount(UserActivityType type, int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (eventsOf(type).size() >= expected) {
                return;
            }
            Thread.sleep(50);
        }
        fail("fewer than " + expected + " " + type + " events within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + eventsOf(type).stream().map(event -> event.getAction()).toList());
    }
}
