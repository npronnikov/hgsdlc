package ru.hgd.sdlc.useractivity;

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
import org.springframework.test.web.servlet.ResultActions;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Поиск журнала по идентификатору сущности на настоящем конвейере: событие записывается службой со
 * ссылками из details (обратный индекс адаптера записи), а страница журнала и выгрузка находят его
 * по идентификатору, которого нет среди колонок строки.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class JournalEntitySearchIntegrationTest {

    private static final String DEFAULT_TEAM_ID = "00000000-0000-0000-0000-000000000001";
    private static final String PASSWORD = "password123";
    private static final long AWAIT_TIMEOUT_SECONDS = 6;
    /** Только события об учётной записи и составе команды: обращения к самому журналу в счёт не идут. */
    private static final String ACCOUNT_EVENTS = "ADMIN_USER_CHANGED";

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
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'");
        eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
    }

    // обращение к журналу с фильтром по сущности названо этой сущностью: по идентификатору видно, кто смотрел её историю
    // (историю сущности читает только аудитор — администратору отбор по сущности закрыт)
    @Test
    void journalAccessWithAnEntityFilterIsFoundByTheSameIdentifier() throws Exception {
        String adminToken = adminToken();
        String accountId = createUserInDefaultTeam(adminToken);
        awaitEvent(UserActivityType.ADMIN_USER_CHANGED, "admin.users.create");

        list(auditorToken(), Map.of("entity_id", accountId, "types", ACCOUNT_EVENTS));
        awaitEvent(UserActivityType.JOURNAL_ACCESSED, "user_activity.list");

        JsonNode accesses = data(list(auditorToken(), Map.of("types", "JOURNAL_ACCESSED", "q", accountId)));
        assertThat(actions(accesses)).containsExactly("user_activity.list");
        assertThat(accesses.get("items").get(0).get("user_id").asText()).isEqualTo(JournalAuditor.USERNAME);
    }

    private List<String> actions(JsonNode page) {
        List<String> actions = new ArrayList<>();
        page.get("items").forEach(item -> actions.add(item.get("action").asText()));
        return actions;
    }

    private JsonNode data(ResultActions actions) throws Exception {
        return objectMapper.readTree(actions.andReturn().getResponse().getContentAsString()).path("data");
    }

    private ResultActions list(String token, Map<String, String> params) throws Exception {
        var request = get("/api/user-activity").header("Authorization", "Bearer " + token);
        params.forEach(request::param);
        return mockMvc.perform(request).andExpect(status().isOk());
    }

    private String adminToken() throws Exception {
        return login("admin", "admin");
    }

    private String login(String username, String password) throws Exception {
        var result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("token").asText();
    }

    // поиск и отбор по сущности видят только аудиторы: проверки читают журнал от его имени
    private String auditorToken() {
        return JournalAuditor.token(getClass(), mockMvc, () -> {
            try {
                return login(JournalAuditor.USERNAME, JournalAuditor.PASSWORD);
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        });
    }

    /** Учётная запись в команде по умолчанию: строка журнала называет её идентификатором. */
    private String createUserInDefaultTeam(String adminToken) throws Exception {
        String username = ("es." + UUID.randomUUID().toString().replace("-", "")).substring(0, 20);
        var result = mockMvc.perform(post("/api/admin/users").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of(
                                "username", username, "display_name", "Erin S.", "password", PASSWORD,
                                "team_role", "DEV", "team_id", DEFAULT_TEAM_ID))))
                .andExpect(status().isCreated()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("id").asText();
    }

    private List<UserActivityEventEntity> eventsOf(UserActivityType type) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
    }

    private void awaitEvent(UserActivityType type, String action) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (eventsOf(type).stream().anyMatch(event -> action.equals(event.getAction()))) {
                return;
            }
            Thread.sleep(50);
        }
        fail("no " + type + " " + action + " event within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + eventsOf(type).stream().map(event -> event.getAction() + "/" + event.getUserId()).toList());
    }
}
