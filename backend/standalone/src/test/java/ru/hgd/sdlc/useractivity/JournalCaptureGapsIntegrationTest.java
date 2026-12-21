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
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.domain.team.Team;
import ru.hgd.sdlc.domain.team.TeamStatus;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Сквозные сценарии журнала на H2: запрос идёт через настоящий конвейер (фильтры, перехватчик,
 * транзакция контроллера), событие читается из таблицы.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class JournalCaptureGapsIntegrationTest {

    private static final String DEFAULT_TEAM_ID = "00000000-0000-0000-0000-000000000001";
    private static final String PASSWORD = "password123";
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
    @Autowired
    private TeamRepository teamRepository;

    @BeforeEach
    void resetJournal() {
        jdbcTemplate.update("DELETE FROM user_activity_events");
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'");
        eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
    }

    @Test
    void pollingAdapterCreateAndUpdateAreJournaledWithoutTheCallbackTokenEvent() throws Exception {
        String username = teamUser("DEV");
        Project project = project(DEFAULT_TEAM_ID);
        String adapters = "/api/projects/" + project.getId() + "/external-gates/adapters";

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("providerType", "jenkins");
        body.put("displayName", "Team CI");
        body.put("configYaml", "connection:\n  baseUrl: http://127.0.0.1:8089\n  username: demo\njob:\n  path: team/gate-job\n");
        body.put("secretInput", "test-token");
        body.put("activate", false);
        body.put("completion_mode", "POLLING");
        body.put("completion_timeout_seconds", 300);
        body.put("poll_interval_seconds", 5);
        MvcResult created = mockMvc.perform(post(adapters).header("Authorization", "Bearer " + login(username))
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated()).andReturn();
        String adapterId = objectMapper.readTree(created.getResponse().getContentAsString())
                .path("data").path("id").asText();

        UserActivityEventEntity createdEvent = awaitEvent("projects.external_gates.adapters.create");
        assertThat(createdEvent.getUserId()).isEqualTo(username);
        assertThat(createdEvent.getEntityType()).isEqualTo("external_gate_adapter");
        assertThat(createdEvent.getEntityId()).isEqualTo(adapterId);
        assertThat(createdEvent.getEntityTitleSnapshot()).isEqualTo("Team CI");
        assertThat(createdEvent.getProjectId()).isEqualTo(project.getId());
        assertThat(createdEvent.getDetailsJson()).contains("\"completion_mode\":\"POLLING\"").contains("\"key_replaced\":true");
        assertThat(createdEvent.getDetailsJson() + createdEvent.getErrorMessage()).doesNotContain("test-token");

        body.put("displayName", "Team CI 2");
        mockMvc.perform(put(adapters + "/" + adapterId).header("Authorization", "Bearer " + login(username))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("displayName", "Team CI 2", "secretInput", "replaced-token"))))
                .andExpect(status().isOk());

        UserActivityEventEntity updated = awaitEvent("projects.external_gates.adapters.update");
        assertThat(updated.getEntityId()).isEqualTo(adapterId);
        assertThat(updated.getEntityTitleSnapshot()).isEqualTo("Team CI 2");
        assertThat(updated.getDetailsJson()).contains("\"key_replaced\":true");
        assertThat(updated.getDetailsJson() + updated.getErrorMessage()).doesNotContain("replaced-token");

        assertThat(eventsOf(UserActivityType.SECRET_VIEW)).isEmpty();
    }

    @Test
    void adapterUpdateThatChangesNothingIsNotJournaledAndRenameShowsTheOldName() throws Exception {
        String username = teamUser("DEV");
        String token = login(username);
        Project project = project(DEFAULT_TEAM_ID);
        String adapters = "/api/projects/" + project.getId() + "/external-gates/adapters";
        MvcResult created = mockMvc.perform(post(adapters).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of(
                                "providerType", "jenkins", "displayName", "Team CI",
                                "configYaml", "connection:\n  baseUrl: http://127.0.0.1:8089\n  username: demo\n"
                                        + "job:\n  path: team/gate-job\n",
                                "secretInput", "test-token", "activate", false, "completion_mode", "POLLING",
                                "completion_timeout_seconds", 300, "poll_interval_seconds", 5))))
                .andExpect(status().isCreated()).andReturn();
        String adapterId = objectMapper.readTree(created.getResponse().getContentAsString()).path("data").path("id").asText();
        awaitEvent("projects.external_gates.adapters.create");

        // переименование: видно старое и новое название
        mockMvc.perform(put(adapters + "/" + adapterId).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"Team CI Renamed\"}"))
                .andExpect(status().isOk());
        UserActivityEventEntity renamed = awaitUserMutation(candidate ->
                "projects.external_gates.adapters.update".equals(candidate.getAction())
                        && adapterId.equals(candidate.getEntityId()));
        JsonNode rename = objectMapper.readTree(renamed.getDetailsJson());
        assertThat(rename.at("/changes/display_name/old").asText()).isEqualTo("Team CI");
        assertThat(rename.at("/changes/display_name/new").asText()).isEqualTo("Team CI Renamed");
        assertThat(rename.path("key_replaced").asBoolean()).isFalse();
        assertThat(rename.path("config_changed").asBoolean()).isFalse();

        // то же название: событие нет; изменён только секрет: виден факт замены
        mockMvc.perform(put(adapters + "/" + adapterId).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"Team CI Renamed\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(put(adapters + "/" + adapterId).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"secretInput\":\"replaced-token\"}"))
                .andExpect(status().isOk());
        awaitUserMutation(candidate ->
                "projects.external_gates.adapters.update".equals(candidate.getAction())
                        && adapterId.equals(candidate.getEntityId())
                        && candidate.getDetailsJson().contains("\"key_replaced\":true"));

        Thread.sleep(500);
        List<UserActivityEventEntity> updates = eventsOf(UserActivityType.USER_MUTATION).stream()
                .filter(event -> "projects.external_gates.adapters.update".equals(event.getAction())
                        && adapterId.equals(event.getEntityId())).toList();
        assertThat(updates).hasSize(2);
        assertThat(updates.get(0).getDetailsJson() + updates.get(1).getDetailsJson())
                .doesNotContain("test-token").doesNotContain("replaced-token");
        assertThat(updates.get(1).getEntityTitleSnapshot()).isEqualTo("Team CI Renamed");
    }

    @Test
    void connectionCheckOfAnUnreachableAdapterIsJournaledAsAFailure() throws Exception {
        String username = teamUser("DEV");
        Project project = project(DEFAULT_TEAM_ID);
        int closedPort;
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        String adapters = "/api/projects/" + project.getId() + "/external-gates/adapters";
        MvcResult created = mockMvc.perform(post(adapters).header("Authorization", "Bearer " + login(username))
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of(
                                "providerType", "jenkins", "displayName", "Unreachable CI",
                                "configYaml", "connection:\n  baseUrl: http://127.0.0.1:" + closedPort
                                        + "\n  username: demo\njob:\n  path: team/gate-job\n",
                                "secretInput", "test-token", "activate", false, "completion_mode", "POLLING",
                                "completion_timeout_seconds", 300, "poll_interval_seconds", 5))))
                .andExpect(status().isCreated()).andReturn();
        String adapterId = objectMapper.readTree(created.getResponse().getContentAsString())
                .path("data").path("id").asText();
        awaitEvent("projects.external_gates.adapters.create");

        // интерфейсу ответ не менялся: 200 и исход в теле
        MvcResult tested = mockMvc.perform(post(adapters + "/" + adapterId + "/test-connection")
                        .header("Authorization", "Bearer " + login(username)))
                .andExpect(status().isOk()).andReturn();
        assertThat(objectMapper.readTree(tested.getResponse().getContentAsString()).path("data").path("ok").asBoolean())
                .isFalse();

        String action = "projects.external_gates.adapters.test_connection";
        UserActivityEventEntity check = awaitEvent(action);
        assertThat(check.getUserId()).isEqualTo(username);
        assertThat(check.getResult().name()).isEqualTo("FAILURE");
        assertThat(check.getErrorCode()).isEqualTo("UNREACHABLE");
        assertThat(check.getErrorMessage()).isNotBlank();
        // недоступный адаптер — эпизод недоступности того же компонента, что и у исходящего вызова
        UserActivityEventEntity outage = awaitEvent("component.unavailable");
        assertThat(outage.getEventType()).isEqualTo(UserActivityType.COMPONENT_UNAVAILABLE);
        assertThat(outage.getEntityType()).isEqualTo("external_gate_adapter");
        assertThat(outage.getEntityId()).isEqualTo(adapterId);
        assertThat(outage.getProjectId()).isEqualTo(project.getId());
        assertThat(check.getEntityType()).isEqualTo("external_gate_adapter");
        assertThat(check.getEntityId()).isEqualTo(adapterId);
        assertThat(check.getEntityTitleSnapshot()).isEqualTo("Unreachable CI");
        assertThat(check.getProjectId()).isEqualTo(project.getId());
        // одна строка на запрос: перехватчик не добавляет свою «успешную»
        Thread.sleep(700);
        assertThat(eventsOf(UserActivityType.USER_MUTATION).stream().filter(event -> action.equals(event.getAction())).count())
                .isEqualTo(1);
    }

    @Test
    void scmProviderAndApiKeyEventsNameTheObjectAndShowTheChange() throws Exception {
        String admin = login("admin");
        String providerName = "GitHub Enterprise " + UUID.randomUUID();
        Map<String, Object> provider = new LinkedHashMap<>();
        provider.put("name", providerName);
        provider.put("scm_provider", "github");
        provider.put("api_base_url", "https://github.example.com/api/v3");
        provider.put("username", "git-bot");
        provider.put("api_token", "secret-token");
        MvcResult created = mockMvc.perform(post("/api/settings/scm-providers").header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(provider)))
                .andExpect(status().isCreated()).andReturn();
        String providerId = objectMapper.readTree(created.getResponse().getContentAsString())
                .path("data").path("id").asText();

        UserActivityEventEntity createEvent = awaitEvent("settings.scm_providers.create");
        assertThat(createEvent.getEntityType()).isEqualTo("scm_provider");
        assertThat(createEvent.getEntityId()).isEqualTo(providerId);
        assertThat(createEvent.getEntityTitleSnapshot()).isEqualTo(providerName);
        assertThat(objectMapper.readTree(createEvent.getDetailsJson()).path("created").path("key_set").asBoolean())
                .isTrue();
        assertThat(createEvent.getDetailsJson() + createEvent.getErrorMessage()).doesNotContain("secret-token");

        provider.put("name", providerName + " Updated");
        provider.put("username", "git-ci");
        // ключ доступа не присылают — сохраняется прежний, изменения нет
        provider.remove("api_token");
        mockMvc.perform(patch("/api/settings/scm-providers/" + providerId).header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(provider)))
                .andExpect(status().isOk());

        UserActivityEventEntity updateEvent = awaitEvent("settings.scm_providers.update");
        JsonNode changes = objectMapper.readTree(updateEvent.getDetailsJson()).path("changes");
        assertThat(changes.path("name").path("old").asText()).isEqualTo(providerName);
        assertThat(changes.path("name").path("new").asText()).isEqualTo(providerName + " Updated");
        assertThat(changes.path("username").path("new").asText()).isEqualTo("git-ci");
        assertThat(changes.has("key_set")).isFalse();

        String keyName = "ci-" + UUID.randomUUID().toString().substring(0, 6);
        MvcResult key = mockMvc.perform(post("/api/settings/api-keys").header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of(
                                "name", keyName, "expires_at", Instant.now().plusSeconds(3600).toString(),
                                "allowed_project_ids", List.of(UUID.randomUUID().toString())))))
                .andExpect(status().isCreated()).andReturn();
        String keyId = objectMapper.readTree(key.getResponse().getContentAsString())
                .path("data").path("key").path("id").asText();
        awaitEvent("api_key.created");

        mockMvc.perform(post("/api/settings/api-keys/" + keyId + "/revoke").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk());

        UserActivityEventEntity revoke = awaitAction("settings.api_keys.revoke");
        assertThat(revoke.getEntityType()).isEqualTo("api_key");
        assertThat(revoke.getEntityId()).isEqualTo(keyId);
        assertThat(revoke.getEntityTitleSnapshot()).isEqualTo(keyName);
        assertThat(objectMapper.readTree(revoke.getDetailsJson()).at("/changes/revoked/new").asBoolean()).isTrue();
    }

    /**
     * Неудачная аутентификация по предъявленному ключу записывается с причиной — как неудачный вход по паролю;
     * предъявленное значение в журнал не попадает.
     */
    @Test
    void rejectedApiKeyIsJournaledWithItsReasonAndNeverItsValue() throws Exception {
        String admin = login("admin");
        String keyName = "ci-" + UUID.randomUUID().toString().substring(0, 6);
        MvcResult created = mockMvc.perform(post("/api/settings/api-keys").header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of(
                                "name", keyName, "expires_at", Instant.now().plusSeconds(3600).toString(),
                                "allowed_project_ids", List.of(UUID.randomUUID().toString())))))
                .andExpect(status().isCreated()).andReturn();
        JsonNode data = objectMapper.readTree(created.getResponse().getContentAsString()).path("data");
        String plaintext = data.path("api_key").asText();
        String keyId = data.path("key").path("id").asText();
        awaitEvent("api_key.created");
        String launch = "/api/external/v1/runs/launch";

        // неизвестный ключ: объект отказа не назван
        String unknown = "hgd_" + UUID.randomUUID().toString().replace("-", "") + "0000";
        mockMvc.perform(post(launch).header("Authorization", "ApiKey " + unknown)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        UserActivityEventEntity unknownEvent = awaitKeyRejection("invalid_api_key");
        assertThat(unknownEvent.getAction()).isEqualTo("api_key.authentication_failed");
        assertThat(unknownEvent.getResult().name()).isEqualTo("FAILURE");
        assertThat(unknownEvent.getUserId()).isEqualTo("anonymous");
        assertThat(unknownEvent.getEntityType()).isEqualTo("api_key");
        assertThat(unknownEvent.getEntityId()).isNull();
        assertThat(unknownEvent.getStatusCode()).isEqualTo(401);
        assertThat(unknownEvent.getAuthMethod()).isEqualTo("api_key");
        assertThat(unknownEvent.getHttpPath()).isEqualTo(launch);

        // отозванный ключ: отказ называет ключ, а не его значение
        mockMvc.perform(post("/api/settings/api-keys/" + keyId + "/revoke").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk());
        awaitAction("settings.api_keys.revoke");
        mockMvc.perform(post(launch).header("Authorization", "ApiKey " + plaintext)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        UserActivityEventEntity revoked = awaitKeyRejection("api_key_revoked");
        assertThat(revoked.getEntityId()).isEqualTo(keyId);
        assertThat(revoked.getEntityTitleSnapshot()).isEqualTo(keyName);
        assertThat(revoked.getUserId()).isEqualTo("admin");
        assertThat(revoked.getStatusCode()).isEqualTo(401);

        for (UserActivityEventEntity event : eventsOf(UserActivityType.API_KEY_USED)) {
            assertThat(event.getDetailsJson() + event.getErrorMessage() + event.getEntityTitleSnapshot()
                    + event.getHttpPath() + event.getUserAgent())
                    .doesNotContain(plaintext).doesNotContain(unknown);
        }
    }

    private UserActivityEventEntity awaitKeyRejection(String errorCode) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            for (UserActivityEventEntity event : eventsOf(UserActivityType.API_KEY_USED)) {
                if (errorCode.equals(event.getErrorCode())) {
                    return event;
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("no api_key.authentication_failed event with " + errorCode);
    }

    @Test
    void userCreatedInsideATeamAndUserDeletedFromATeamAreMembershipEvents() throws Exception {
        String username = teamUser("DEV");
        UserActivityEventEntity added = awaitAction("teams.member_added");
        assertThat(added.getDetailsJson()).contains("\"object_login\":\"" + username + "\"");
        assertThat(added.getEntityId()).isEqualTo(DEFAULT_TEAM_ID);
        assertThat(objectMapper.readTree(added.getDetailsJson()).at("/team_role/new").asText()).isEqualTo("DEV");

        JsonNode user = findUser(username);
        mockMvc.perform(delete("/api/admin/users/" + user.path("id").asText())
                        .header("Authorization", "Bearer " + login("admin")))
                .andExpect(status().is2xxSuccessful());

        UserActivityEventEntity removed = awaitAction("teams.member_removed");
        assertThat(removed.getDetailsJson()).contains("\"object_login\":\"" + username + "\"");
        assertThat(removed.getEntityId()).isEqualTo(DEFAULT_TEAM_ID);
        assertThat(objectMapper.readTree(removed.getDetailsJson()).at("/team_role/old").asText()).isEqualTo("DEV");
    }

    @Test
    void foreignObjectKeepsTheNotFoundResponseButIsJournaledAsDeniedAccess() throws Exception {
        String username = teamUser("DEV");
        String member = login(username);
        Project foreign = project(UUID.randomUUID().toString());
        UUID missing = UUID.randomUUID();

        MvcResult response = mockMvc.perform(get("/api/projects/" + foreign.getId()).header("Authorization", "Bearer " + member))
                .andExpect(status().isNotFound()).andReturn();
        // клиенту объект по-прежнему «не найден» — его существование не раскрывается
        assertThat(response.getResponse().getContentAsString())
                .contains("\"code\":\"not_found\"").contains("Project not found: " + foreign.getId());
        mockMvc.perform(get("/api/projects/" + missing).header("Authorization", "Bearer " + member))
                .andExpect(status().isNotFound());

        UserActivityEventEntity denied = awaitType(UserActivityType.ACCESS_DENIED);
        assertThat(denied.getAction()).isEqualTo("projects.get");
        assertThat(denied.getUserId()).isEqualTo(username);
        assertThat(denied.getProjectId()).isEqualTo(foreign.getId());
        assertThat(objectMapper.readTree(denied.getDetailsJson()).path("resource").asText())
                .isEqualTo("/api/projects/{projectId}");
        assertThat(denied.getStatusCode()).isEqualTo(404);
        // а журнал называет отказ отказом, стабильным кодом и с названием объекта
        assertThat(denied.getErrorCode()).isEqualTo("access_denied_foreign_object");
        assertThat(denied.getErrorMessage()).isEqualTo("Access to an object of another team is denied");
        assertThat(denied.getEntityType()).isEqualTo("project");
        assertThat(denied.getEntityId()).isEqualTo(foreign.getId().toString());
        assertThat(denied.getEntityTitleSnapshot()).isEqualTo(foreign.getName());
        Thread.sleep(400);
        // отсутствующего объекта отказом не считают
        assertThat(eventsOf(UserActivityType.ACCESS_DENIED)).hasSize(1);
    }

    @Test
    void entityTitleIsMaskedBeforeItIsStored() throws Exception {
        Project project = project(DEFAULT_TEAM_ID);
        mockMvc.perform(patch("/api/projects/" + project.getId()).header("Authorization", "Bearer " + login("admin"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "Release password=Zx9TopSecretValue",
                                "resource_version", 0))))
                .andExpect(status().isOk());

        UserActivityEventEntity event = awaitType(UserActivityType.USER_MUTATION);
        assertThat(event.getAction()).isEqualTo("projects.update");
        assertThat(event.getEntityTitleSnapshot()).doesNotContain("Zx9TopSecretValue").contains("Release");
    }

    @Test
    void mcpServerConfigurationIsReadableByFieldNameAndInsideNestedObjects() throws Exception {
        String admin = login("admin");
        String name = "mcp-" + UUID.randomUUID().toString().substring(0, 8);
        Map<String, Object> created = mcpServer(name, "on");
        MvcResult result = mockMvc.perform(post("/api/settings/mcp-servers").header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(created)))
                .andExpect(status().isCreated()).andReturn();
        String serverId = objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("id").asText();

        UserActivityEventEntity createEvent = awaitAction("settings.mcp_servers.create");
        JsonNode state = objectMapper.readTree(createEvent.getDetailsJson()).path("created");
        assertThat(createEvent.getDetailsJson()).doesNotContain("[truncated]").doesNotContain("tok_live_123");
        assertThat(state.at("/config.connection/auth/type").asText()).isEqualTo("BEARER");
        assertThat(state.at("/config.connection/auth/token").asText()).isEqualTo("[redacted]");
        assertThat(state.at("/config.headers/X-Trace/value").asText()).isEqualTo("on");
        assertThat(state.at("/config.environment/REGION/value").asText()).isEqualTo("eu");

        Map<String, Object> updated = mcpServer(name, "off");
        updated.put("resource_version", 0L);
        mockMvc.perform(put("/api/settings/mcp-servers/" + serverId).header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(updated)))
                .andExpect(status().isOk());

        UserActivityEventEntity updateEvent = awaitAction("settings.mcp_servers.update");
        JsonNode changes = objectMapper.readTree(updateEvent.getDetailsJson()).path("changes");
        assertThat(updateEvent.getDetailsJson()).doesNotContain("[truncated]").doesNotContain("tok_live_123");
        assertThat(changes.path("config.headers.X-Trace.value").path("old").asText()).isEqualTo("on");
        assertThat(changes.path("config.headers.X-Trace.value").path("new").asText()).isEqualTo("off");
        assertThat(changes.has("config.environment")).isFalse();
        assertThat(changes.has("config.connection")).isFalse();
    }

    private static Map<String, Object> mcpServer(String name, String traceValue) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("connection", Map.of("type", "REMOTE_ENDPOINT", "url", "https://mcp.example.test/mcp",
                "auth", Map.of("type", "BEARER", "token", Map.of("kind", "PLAIN", "value", "tok_live_123"))));
        config.put("headers", List.of(Map.of("name", "X-Trace", "value", Map.of("kind", "PLAIN", "value", traceValue)),
                Map.of("name", "X-Other", "value", Map.of("kind", "PLAIN", "value", "keep"))));
        config.put("environment", List.of(Map.of("name", "REGION", "value", Map.of("kind", "PLAIN", "value", "eu"))));
        Map<String, Object> server = new LinkedHashMap<>();
        server.put("canonical_name", name);
        server.put("enabled", true);
        server.put("transport", "HTTP");
        server.put("config", config);
        return server;
    }

    // ---------- helpers ----------

    private String teamUser(String role) throws Exception {
        String username = ("cg." + UUID.randomUUID().toString().replace("-", "")).substring(0, 20);
        mockMvc.perform(post("/api/admin/users").header("Authorization", "Bearer " + login("admin"))
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of(
                                "username", username, "display_name", "Gap " + username.substring(3, 8),
                                "password", PASSWORD, "team_role", role, "team_id", DEFAULT_TEAM_ID))))
                .andExpect(status().isCreated());
        return username;
    }

    private Project project(String teamId) {
        Instant now = Instant.now();
        if (!DEFAULT_TEAM_ID.equals(teamId)) {
            teamRepository.save(Team.builder().id(UUID.fromString(teamId)).name("Gaps team " + teamId.substring(0, 4))
                    .defaultTeam(false).status(TeamStatus.ACTIVE).createdAt(now).updatedAt(now).build());
        }
        UUID projectId = UUID.randomUUID();
        Project project = Project.builder().id(projectId).name("Gaps " + projectId.toString().substring(0, 6))
                .teamId(UUID.fromString(teamId)).status(ProjectStatus.ACTIVE).createdAt(now).updatedAt(now).build();
        return projectRepository.save(project);
    }

    private String login(String username) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"%s\",\"password\":\"%s\"}".formatted(username,
                                "admin".equals(username) ? "admin" : PASSWORD)))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("token").asText();
    }

    private JsonNode findUser(String username) throws Exception {
        JsonNode users = objectMapper.readTree(mockMvc.perform(get("/api/admin/users")
                        .header("Authorization", "Bearer " + login("admin"))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).path("data");
        for (JsonNode user : users) {
            if (username.equals(user.path("username").asText())) {
                return user;
            }
        }
        throw new IllegalStateException("user not found: " + username);
    }

    private List<UserActivityEventEntity> eventsOf(UserActivityType type) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
    }

    private UserActivityEventEntity awaitAction(String action) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            List<UserActivityEventEntity> events = activityRepository.findEvents(new UserActivityEventFilter(
                    null, null, null, null, null, null, null, null, null, null, null), 500);
            for (UserActivityEventEntity event : events) {
                if (action.equals(event.getAction())) {
                    return event;
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("no journal event " + action);
    }

    private UserActivityEventEntity awaitEvent(String action) throws InterruptedException {
        return awaitAction(action);
    }

    private UserActivityEventEntity awaitUserMutation(java.util.function.Predicate<UserActivityEventEntity> criteria)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        List<UserActivityEventEntity> seen = List.of();
        while (System.nanoTime() < deadline) {
            seen = eventsOf(UserActivityType.USER_MUTATION);
            for (UserActivityEventEntity event : seen) {
                if (criteria.test(event)) {
                    return event;
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("no USER_MUTATION event within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + seen.stream().map(event -> event.getAction() + "/" + event.getEntityId()).toList());
    }

    private UserActivityEventEntity awaitType(UserActivityType type) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (!eventsOf(type).isEmpty()) {
                return eventsOf(type).get(0);
            }
            Thread.sleep(50);
        }
        throw new AssertionError("no journal event of type " + type);
    }
}
