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
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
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
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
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
    @Autowired
    private ExternalGateProperties externalGateProperties;

    @BeforeEach
    void resetJournal() {
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'");
        eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
    }

    @Test
    void adapterCreateAndUpdateAreJournaledByTheHttpLayerWithoutTheSecret() throws Exception {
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
        assertThat(createdEvent.getProjectId()).isEqualTo(project.getId());
        assertThat(details(createdEvent).has("changes")).isFalse();
        // путь задания из конфигурации и секрет — не содержимое журнала
        assertThat(stored(createdEvent)).doesNotContain("gate-job");
        assertThat(stored(createdEvent)).doesNotContain("test-token");

        body.put("displayName", "Team CI 2");
        mockMvc.perform(put(adapters + "/" + adapterId).header("Authorization", "Bearer " + login(username))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(adapterBody(adapterId,
                                Map.of("displayName", "Team CI 2", "secretInput", "replaced-token")))))
                .andExpect(status().isOk());

        UserActivityEventEntity updated = awaitUserMutation(event -> adapterId.equals(event.getEntityId())
                && "projects.external_gates.adapters.update".equals(event.getAction()));
        assertThat(updated.getUserId()).isEqualTo(username);
        assertThat(updated.getEntityType()).isEqualTo("external_gate_adapter");
        assertThat(updated.getProjectId()).isEqualTo(project.getId());
        assertThat(details(updated).has("changes")).isFalse();
        assertThat(stored(updated)).doesNotContain("replaced-token");

        assertThat(eventsOf(UserActivityType.ADMIN_SETTINGS_CHANGED)).isEmpty();
    }

    /**
     * Переименование, сохранение без изменения и замена секрета — три успешных запроса изменения, и каждый
     * оставляет свою строку: журнал не сравнивает состояние адаптера до и после. Секреты — ни в одной строке.
     */
    @Test
    void adapterRenameUnchangedSaveAndSecretReplacementAreEachJournaledWithoutTheSecret() throws Exception {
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

        // переименование
        mockMvc.perform(put(adapters + "/" + adapterId).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(adapterBody(adapterId, "{\"displayName\":\"Team CI Renamed\"}")))
                .andExpect(status().isOk());
        awaitUpdates(adapterId, 1);

        // то же название: состояние не изменилось, запрос изменения всё равно записывается
        mockMvc.perform(put(adapters + "/" + adapterId).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(adapterBody(adapterId, "{\"displayName\":\"Team CI Renamed\"}")))
                .andExpect(status().isOk());
        awaitUpdates(adapterId, 2);
        // изменён только секрет: строка тоже есть, значение секрета — нет
        mockMvc.perform(put(adapters + "/" + adapterId).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(adapterBody(adapterId, "{\"secretInput\":\"replaced-token\"}")))
                .andExpect(status().isOk());

        List<UserActivityEventEntity> updates = awaitUpdates(adapterId, 3);
        assertThat(updates).allSatisfy(event -> {
            assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
            assertThat(event.getUserId()).isEqualTo(username);
            assertThat(event.getEntityType()).isEqualTo("external_gate_adapter");
            assertThat(event.getProjectId()).isEqualTo(project.getId());
            assertThat(details(event).has("changes")).isFalse();
        });
        assertThat(updates.toString()).doesNotContain("test-token").doesNotContain("replaced-token");
    }

    /** Отказ проверки связи пришёл с ответом 200: событие — неудача с разрешённым кодом причины, без текста отказа и секрета. */
    @Test
    void connectionCheckWithHttpOkIsAJournalFailureWithTheAllowedCodeAndNoSecret() throws Exception {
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
        awaitEvent(action);
        // одна попытка — одна строка: неудача с кодом причины; текст отказа с адресом внешней системы не хранится
        List<UserActivityEventEntity> checks = eventsOf(UserActivityType.USER_MUTATION).stream()
                .filter(event -> action.equals(event.getAction())).toList();
        assertThat(checks).hasSize(1);
        assertThat(checks.get(0).getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(checks.get(0).getErrorCode()).isEqualTo("UNREACHABLE");
        assertThat(checks.get(0).getStatusCode()).isEqualTo(200);
        assertThat(checks.get(0).toString()).doesNotContain("127.0.0.1:" + closedPort);
        assertThat(eventsOf(UserActivityType.USER_MUTATION).toString()).doesNotContain("test-token");
    }

    /** Конфигурация с параметром обратного вызова: без него режим обратного вызова не сохраняется. */
    private static final String CALLBACK_YAML = "connection:\n  baseUrl: http://127.0.0.1:8089\n  username: demo\n"
            + "job:\n  path: team/gate-job\nrequest:\n  parameters:\n"
            + "    - {name: RETURN_URL, value: '${gate.callback_url}', in: body}\n";

    /**
     * Режим обратного вызова включается, отключается и включается снова сохранениями: каждое из них — строка
     * журнала. Токен обратного вызова показан один раз в ответе, секреты заданы в теле — журнал не знает ни того, ни других.
     */
    @Test
    void callbackAdapterModeSwitchesAreEachJournaledWithoutTheTokens() throws Exception {
        String token = login(teamUser("DEV"));
        Project project = project(DEFAULT_TEAM_ID);
        String adapters = "/api/projects/" + project.getId() + "/external-gates/adapters";
        externalGateProperties.setPublicBaseUrl("https://platform.example");
        try {
            // создание сразу в режиме обратного вызова
            MvcResult created = mockMvc.perform(post(adapters).header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of(
                                    "providerType", "jenkins", "displayName", "Callback CI", "configYaml", CALLBACK_YAML,
                                    "secretInput", "test-token", "activate", false, "completion_mode", "CALLBACK"))))
                    .andExpect(status().isCreated()).andReturn();
            JsonNode view = objectMapper.readTree(created.getResponse().getContentAsString()).path("data");
            String callbackToken = view.path("callback_token").asText();
            assertThat(callbackToken).isNotBlank();
            String adapterId = view.path("id").asText();

            UserActivityEventEntity mutation = awaitUserMutation(event -> adapterId.equals(event.getEntityId())
                    && "projects.external_gates.adapters.create".equals(event.getAction()));
            assertThat(mutation.getEntityType()).isEqualTo("external_gate_adapter");
            assertThat(mutation.getProjectId()).isEqualTo(project.getId());

            // обратный вызов отключается тем же сохранением
            mockMvc.perform(put(adapters + "/" + adapterId).header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON).content(adapterBody(adapterId, "{\"completion_mode\":\"POLLING\"}")))
                    .andExpect(status().isOk());
            awaitUpdates(adapterId, 1);

            // включение обратного вызова одним сохранением с переименованием и заменой секрета
            mockMvc.perform(put(adapters + "/" + adapterId).header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(adapterBody(adapterId, Map.of(
                                    "displayName", "Callback CI 2", "secretInput", "replaced-token",
                                    "completion_mode", "CALLBACK", "configYaml", CALLBACK_YAML)))))
                    .andExpect(status().isOk());
            assertThat(awaitUpdates(adapterId, 2)).allSatisfy(event -> assertThat(event.getResult())
                    .isEqualTo(ActivityResult.SUCCESS));
            // токен показан один раз в ответе; журнал его не знает — как и секреты. Событий показа токена нет
            assertThat(eventsOf(UserActivityType.ADMIN_SETTINGS_CHANGED)).isEmpty();
            assertThat(eventsOf(UserActivityType.USER_MUTATION).toString())
                    .doesNotContain(callbackToken).doesNotContain("test-token").doesNotContain("replaced-token")
                    .doesNotContain("gate-job");
        } finally {
            externalGateProperties.setPublicBaseUrl("");
        }
    }

    @Test
    void failedAdapterOperationKeepsTheAdapterNameAndProject() throws Exception {
        String token = login(teamUser("DEV"));
        Project project = project(DEFAULT_TEAM_ID);
        String adapters = "/api/projects/" + project.getId() + "/external-gates/adapters";
        MvcResult created = mockMvc.perform(post(adapters).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of(
                                "providerType", "jenkins", "displayName", "Team CI",
                                "configYaml", "connection:\n  baseUrl: http://127.0.0.1:8089\n  username: demo\n"
                                        + "job:\n  path: team/gate-job\n",
                                "secretInput", "test-token", "activate", false, "completion_mode", "POLLING"))))
                .andExpect(status().isCreated()).andReturn();
        String adapterId = objectMapper.readTree(created.getResponse().getContentAsString())
                .path("data").path("id").asText();
        awaitEvent("projects.external_gates.adapters.create");

        // 400: статус нельзя снять сохранением — удаление отдельным маршрутом; 400: токен у адаптера с опросом
        mockMvc.perform(put(adapters + "/" + adapterId).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(adapterBody(adapterId, "{\"status\":\"DISABLED\"}")))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post(adapters + "/" + adapterId + "/callback-token/rotate").header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());

        // неудачная замена токена — не создание: имя действия то же, что у успешной
        awaitUserMutation(event -> "projects.external_gates.adapters.callback_token.rotate".equals(event.getAction())
                && adapterId.equals(event.getEntityId()));
        // неудачная операция с адаптером называет его тип, идентификатор и проект
        assertThat(eventsOf(UserActivityType.USER_MUTATION)).filteredOn(event -> adapterId.equals(event.getEntityId())
                && event.getResult() == ActivityResult.FAILURE).hasSize(2).allSatisfy(event -> {
                    assertThat(event.getStatusCode()).isEqualTo(400);
                    assertThat(event.getProjectId()).isEqualTo(project.getId());
                    assertThat(event.getEntityType()).isEqualTo("external_gate_adapter");
                });
    }

    /** Удаление адаптера — строка журнала: объект, проект и исход; имя и состояние адаптера журнал не читает. */
    @Test
    void adapterDeletionIsJournaledWithTheAdapterAndItsProject() throws Exception {
        String token = login(teamUser("DEV"));
        Project project = project(DEFAULT_TEAM_ID);
        String adapters = "/api/projects/" + project.getId() + "/external-gates/adapters";
        MvcResult created = mockMvc.perform(post(adapters).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of(
                                "providerType", "jenkins", "displayName", "Doomed CI",
                                "configYaml", "connection:\n  baseUrl: http://127.0.0.1:8089\n  username: demo\n"
                                        + "job:\n  path: team/gate-job\n",
                                "secretInput", "test-token", "activate", false, "completion_mode", "POLLING"))))
                .andExpect(status().isCreated()).andReturn();
        String adapterId = objectMapper.readTree(created.getResponse().getContentAsString())
                .path("data").path("id").asText();
        awaitEvent("projects.external_gates.adapters.create");

        mockMvc.perform(delete(adapters + "/" + adapterId).header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());

        UserActivityEventEntity removed = awaitUserMutation(event -> adapterId.equals(event.getEntityId())
                && "projects.external_gates.adapters.delete".equals(event.getAction()));
        assertThat(removed.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(removed.getStatusCode()).isEqualTo(204);
        assertThat(removed.getEntityType()).isEqualTo("external_gate_adapter");
        assertThat(removed.getProjectId()).isEqualTo(project.getId());
        // состояние удалённого адаптера журнал не снимает; секреты в строке не остаются
        JsonNode details = details(removed);
        assertThat(details.has("before")).isFalse();
        assertThat(details.has("changes")).isFalse();
        assertThat(stored(removed)).doesNotContain("test-token").doesNotContain("gate-job");
    }

    @Test
    void scmProviderAndApiKeyEventsNameTheObjectByItsIdAndKeepTheRequestFacts() throws Exception {
        String admin = login("admin");
        String providerName = "GitHub Enterprise " + UUID.randomUUID();
        String projectId = project(DEFAULT_TEAM_ID).getId().toString();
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
        assertThat(createEvent.getUserId()).isEqualTo("admin");
        assertThat(createEvent.getEntityType()).isEqualTo("scm_provider");
        assertThat(createEvent.getEntityId()).isEqualTo(providerId);
        assertThat(createEvent.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(stored(createEvent)).doesNotContain("secret-token");

        provider.put("name", providerName + " Updated");
        provider.put("username", "git-ci");
        // ключ доступа не присылают — сохраняется прежний; сохранение записывается, значения полей журнал не снимает
        provider.remove("api_token");
        mockMvc.perform(patch("/api/settings/scm-providers/" + providerId).header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(provider)))
                .andExpect(status().isOk());

        UserActivityEventEntity updateEvent = awaitAction("settings.scm_providers.update");
        assertThat(updateEvent.getEntityType()).isEqualTo("scm_provider");
        assertThat(updateEvent.getEntityId()).isEqualTo(providerId);
        assertThat(details(updateEvent).has("changes")).isFalse();
        assertThat(stored(updateEvent))
                .doesNotContain("secret-token").doesNotContain("git-ci");

        String keyName = "ci-" + UUID.randomUUID().toString().substring(0, 6);
        MvcResult key = mockMvc.perform(post("/api/settings/api-keys").header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of(
                                "name", keyName, "expires_at", Instant.now().plusSeconds(3600).toString(),
                                "key_type", "SYSTEM",
                                "allowed_project_ids", List.of(projectId)))))
                .andExpect(status().isCreated()).andReturn();
        String keyId = objectMapper.readTree(key.getResponse().getContentAsString())
                .path("data").path("key").path("id").asText();
        awaitEvent("settings.api_keys.create");

        mockMvc.perform(post("/api/settings/api-keys/" + keyId + "/revoke").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk());

        UserActivityEventEntity revoke = awaitAction("settings.api_keys.revoke");
        assertThat(revoke.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(revoke.getEntityType()).isEqualTo("api_key");
        assertThat(revoke.getEntityId()).isEqualTo(keyId);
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
                                "key_type", "SYSTEM",
                                "allowed_project_ids", List.of(project(DEFAULT_TEAM_ID).getId().toString())))))
                .andExpect(status().isCreated()).andReturn();
        JsonNode data = objectMapper.readTree(created.getResponse().getContentAsString()).path("data");
        String plaintext = data.path("api_key").asText();
        String keyId = data.path("key").path("id").asText();
        awaitEvent("settings.api_keys.create");
        String launch = "/api/external/v1/runs/launch";

        // неизвестный ключ: объект отказа не назван идентификатором, и значение ключа — не журнал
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

        // Отказ до аутентификации не подтверждает личность предъявителя.
        mockMvc.perform(post("/api/settings/api-keys/" + keyId + "/revoke").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk());
        awaitAction("settings.api_keys.revoke");
        mockMvc.perform(post(launch).header("Authorization", "ApiKey " + plaintext)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        UserActivityEventEntity revoked = awaitKeyRejection("api_key_revoked");
        assertThat(revoked.getEntityId()).isNull();
        assertThat(revoked.getEntityTitleSnapshot()).isNull();
        assertThat(revoked.getUserId()).isEqualTo("anonymous");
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

    // членство в команде — не отдельное событие: журнал пишет сам запрос к учётной записи, одна строка на запрос
    @Test
    void userOfATeamIsJournaledByTheRequestsToTheAccountOnly() throws Exception {
        String username = teamUser("DEV");

        UserActivityEventEntity created = awaitAction("admin.users.create");
        JsonNode user = findUser(username);
        assertThat(created.getEventType()).isEqualTo(UserActivityType.ADMIN_USER_CHANGED);
        assertThat(created.getEntityType()).isEqualTo("user");
        assertThat(created.getEntityId()).isEqualTo(user.path("id").asText());
        assertThat(created.getUserId()).isEqualTo("admin");
        assertThat(created.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(String.valueOf(created.getDetailsJson())).doesNotContain(username).doesNotContain("team_role");

        mockMvc.perform(delete("/api/admin/users/" + user.path("id").asText())
                        .header("Authorization", "Bearer " + login("admin")))
                .andExpect(status().is2xxSuccessful());

        UserActivityEventEntity deleted = awaitAction("admin.users.delete");
        assertThat(deleted.getEntityId()).isEqualTo(user.path("id").asText());
        assertThat(deleted.getResult()).isEqualTo(ActivityResult.SUCCESS);
        Thread.sleep(700);
        assertThat(eventsOf(UserActivityType.ADMIN_USER_CHANGED).stream()
                .filter(event -> event.getSeq() >= created.getSeq() && "admin".equals(event.getUserId()))
                .sorted(java.util.Comparator.comparing(UserActivityEventEntity::getSeq))
                .map(UserActivityEventEntity::getAction).toList())
                .containsExactly("admin.users.create", "admin.users.delete");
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
        assertThat(details(denied).path("resource").asText())
                .isEqualTo("/api/projects/{projectId}");
        assertThat(denied.getStatusCode()).isEqualTo(404);
        // а журнал называет отказ отказом, стабильным кодом и объектом из пути
        assertThat(denied.getErrorCode()).isEqualTo("access_denied_foreign_object");
        assertThat(denied.getErrorMessage()).isNull();
        assertThat(denied.getEntityType()).isEqualTo("project");
        assertThat(denied.getEntityId()).isEqualTo(foreign.getId().toString());
        assertThat(denied.getProjectId()).isEqualTo(foreign.getId());
        Thread.sleep(400);
        // отсутствующего объекта отказом не считают
        assertThat(eventsOf(UserActivityType.ACCESS_DENIED)).hasSize(1);
    }

    /** Название объекта журнал больше не снимает: значение из тела, похожее на секрет, не попадает в строку вообще. */
    @Test
    void secretLookingValueOfTheRequestNameIsNotStoredWithTheEvent() throws Exception {
        Project project = project(DEFAULT_TEAM_ID);
        mockMvc.perform(patch("/api/projects/" + project.getId()).header("Authorization", "Bearer " + login("admin"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "Release password=Zx9TopSecretValue",
                                "resource_version", 0))))
                .andExpect(status().isOk());

        UserActivityEventEntity event = awaitType(UserActivityType.USER_MUTATION);
        assertThat(event.getAction()).isEqualTo("projects.update");
        assertThat(event.getEntityId()).isEqualTo(project.getId().toString());
        assertThat(event.getResult()).isEqualTo(ActivityResult.SUCCESS);
        assertThat(String.valueOf(event.getDetailsJson()) + event.getErrorMessage() + event.getEntityTitleSnapshot())
                .doesNotContain("Zx9TopSecretValue");
    }

    /** Создание и сохранение сервера MCP записываются; конфигурация — токен, заголовки, переменные — в журнал не попадает. */
    @Test
    void mcpServerCreateAndUpdateAreJournaledWithoutTheConfigurationValues() throws Exception {
        String admin = login("admin");
        String name = "mcp-" + UUID.randomUUID().toString().substring(0, 8);
        Map<String, Object> created = mcpServer(name, "on");
        MvcResult result = mockMvc.perform(post("/api/settings/mcp-servers").header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(created)))
                .andExpect(status().isCreated()).andReturn();
        String serverId = objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("id").asText();

        UserActivityEventEntity createEvent = awaitAction("settings.mcp_servers.create");
        assertThat(createEvent.getEntityType()).isEqualTo("mcp_server");
        assertThat(createEvent.getEntityId()).isEqualTo(serverId);
        // ни токена авторизации, ни значений заголовков и переменных, ни обрезанных остатков
        assertThat(stored(createEvent)).doesNotContain("[truncated]").doesNotContain("tok_live_123")
                .doesNotContain("\"on\"").doesNotContain("\"eu\"").doesNotContain("\"value\"");
        assertThat(details(createEvent).has("created")).isFalse();

        Map<String, Object> updated = mcpServer(name, "off");
        updated.put("resource_version", 0L);
        mockMvc.perform(put("/api/settings/mcp-servers/" + serverId).header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(updated)))
                .andExpect(status().isOk());

        UserActivityEventEntity updateEvent = awaitAction("settings.mcp_servers.update");
        assertThat(updateEvent.getEntityId()).isEqualTo(serverId);
        assertThat(stored(updateEvent)).doesNotContain("[truncated]").doesNotContain("tok_live_123")
                .doesNotContain("\"off\"").doesNotContain("\"eu\"").doesNotContain("\"value\"");
        assertThat(details(updateEvent).has("changes")).isFalse();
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

    /** Сведения события; у события без сведений — пустой объект. */
    private JsonNode details(UserActivityEventEntity event) throws Exception {
        return event.getDetailsJson() == null ? objectMapper.readTree("{}") : objectMapper.readTree(event.getDetailsJson());
    }

    /** Всё, что строка журнала хранит текстом: сведения, сообщение, заголовок объекта. */
    private static String stored(UserActivityEventEntity event) {
        return event.getDetailsJson() + " " + event.getErrorMessage() + " " + event.getEntityTitleSnapshot();
    }

    /** Тело изменения адаптера без версии: как и в базе, адаптер версии не требует. */
    private String adapterBody(String adapterId, String json) {
        return json;
    }

    private Map<String, Object> adapterBody(String adapterId, Map<String, Object> body) {
        return body;
    }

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

    /** Строки изменения адаптера и ждёт, пока их не станет не меньше нужного числа. */
    private List<UserActivityEventEntity> awaitUpdates(String adapterId, int expected) throws InterruptedException {
        String action = "projects.external_gates.adapters.update";
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        List<UserActivityEventEntity> updates = List.of();
        while (System.nanoTime() < deadline) {
            updates = eventsOf(UserActivityType.USER_MUTATION).stream()
                    .filter(event -> action.equals(event.getAction()) && adapterId.equals(event.getEntityId())).toList();
            if (updates.size() >= expected) {
                return updates;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("fewer than " + expected + " " + action + " events; found " + updates.size());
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
