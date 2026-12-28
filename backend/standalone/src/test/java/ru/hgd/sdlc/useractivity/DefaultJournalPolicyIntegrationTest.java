package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.useractivity.config.AuditUserActivityProperties;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.useractivity.ActivityCategory;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Политика по умолчанию — без настройки развёртывания: на настоящем конвейере запроса. Тестовый
 * профиль снимает её, чтобы остальные тесты проверяли переключатели на пустой политике, поэтому
 * контекст этого класса получает политику, с которой запускается площадка.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DefaultJournalPolicyIntegrationTest {

    private static final long AWAIT_TIMEOUT_SECONDS = 6;

    @DynamicPropertySource
    static void defaultPolicy(DynamicPropertyRegistry registry) {
        AuditUserActivityProperties defaults = new AuditUserActivityProperties();
        registry.add("user-audit.mandatory-categories",
                () -> String.join(",", defaults.getMandatoryCategories().stream().map(ActivityCategory::key).toList()));
        registry.add("user-audit.min-retention-days", defaults::getMinRetentionDays);
        registry.add("user-audit.events.user-view.enabled",
                () -> defaults.defaultsFor(ActivityCategory.USER_VIEW).isEnabled());
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private UserActivityRepository activityRepository;
    @Autowired
    private UserActivityWriter writer;
    @Autowired
    private ProjectRepository projectRepository;

    @BeforeEach
    void clearJournal() {
        // событие политики пишется при старте контекста, события предыдущего теста — после ответа,
        // и обе записи ведёт отдельная нить: ждём, пока очередь пуста некоторое время подряд, иначе
        // опоздавшая запись ложится в уже очищенную таблицу и попадает в отбор следующего теста
        await().during(Duration.ofMillis(500)).atMost(Duration.ofSeconds(AWAIT_TIMEOUT_SECONDS))
                .until(() -> writer.pendingCount() == 0);
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'");
    }

    @Test
    void mandatoryCategoriesCannotBeSwitchedOffOrShortened() throws Exception {
        String admin = login();
        JsonNode categories = data(mockMvc.perform(get("/api/settings/user-activity")
                .header("Authorization", "Bearer " + admin)).andExpect(status().isOk()));
        assertThat(categories).hasSize(ActivityCategory.values().length);
        for (JsonNode category : categories) {
            assertThat(category.path("mandatory").asBoolean()).as(category.path("key").asText())
                    .isEqualTo(!ActivityCategory.ASSISTANT.key().equals(category.path("key").asText()));
        }

        mockMvc.perform(patch("/api/settings/user-activity/auth").header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(patch("/api/settings/user-activity/assistant").header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"retention_days\":30}"))
                .andExpect(status().isBadRequest());

        awaitEvent(UserActivityType.ADMIN_AUDIT_TOGGLED, "audit.category.rejected", 2);
        assertThat(events(UserActivityType.ADMIN_AUDIT_TOGGLED))
                .allSatisfy(event -> {
                    assertThat(event.getErrorCode()).isEqualTo("policy_violation");
                    assertThat(event.getResult().name()).isEqualTo("FAILURE");
                })
                .extracting(event -> event.getDetailsJson())
                .anySatisfy(details -> assertThat(details).contains("\"category\":\"auth\""))
                .anySatisfy(details -> assertThat(details).contains("\"category\":\"assistant\""));
        // политика не сдвинулась, а обязательная категория продолжает записываться
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'", Integer.class))
                .isZero();
        long logins = adminLogins();
        int loginEvents = events(UserActivityType.LOGIN).size();

        login();

        // запись журнала асинхронная: строка входа кладётся писателем, а не в нити запроса
        awaitEvent(UserActivityType.LOGIN, "auth.login", loginEvents + 1);
        assertThat(adminLogins()).isEqualTo(logins + 1);
    }

    private long adminLogins() {
        return events(UserActivityType.LOGIN).stream().filter(event -> event.getUserId().equals("admin")).count();
    }

    @Test
    void pageViewsAreRecordedWithoutSwitchingThemOn() throws Exception {
        String admin = login();
        UUID projectId = UUID.randomUUID();
        Instant now = Instant.now();
        projectRepository.save(Project.builder().id(projectId).name("Viewed by default")
                .teamId(Project.DEFAULT_TEAM_ID).status(ProjectStatus.ACTIVE).createdAt(now).updatedAt(now).build());

        mockMvc.perform(get("/api/projects/" + projectId).header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk());

        awaitEvent(UserActivityType.USER_VIEW, "projects.get", 1);
        UserActivityEventEntity view = events(UserActivityType.USER_VIEW).get(0);
        assertThat(view.getUserId()).isEqualTo("admin");
        assertThat(view.getEntityId()).isEqualTo(projectId.toString());
    }

    private String login() throws Exception {
        String body = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", "admin", "password", "admin"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).path("data").path("token").asText();
    }

    private JsonNode data(org.springframework.test.web.servlet.ResultActions actions) throws Exception {
        return objectMapper.readTree(actions.andReturn().getResponse().getContentAsString()).path("data");
    }

    private List<UserActivityEventEntity> events(UserActivityType type) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
    }

    private void awaitEvent(UserActivityType type, String action, int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (events(type).stream().filter(event -> action.equals(event.getAction())).count() >= expected) {
                return;
            }
            Thread.sleep(50);
        }
        fail("no " + type + " " + action + " events within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + events(type).stream().map(event -> event.getAction() + "/" + event.getUserId()).toList());
    }
}
