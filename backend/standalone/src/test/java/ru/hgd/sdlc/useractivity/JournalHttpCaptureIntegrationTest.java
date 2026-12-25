package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import ru.hgd.sdlc.application.assistant.service.AssistantChatService;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Захват событий HTTP-перехватчиком на настоящем конвейере запроса: отказы доступа на маршрутах,
 * успех которых записывает служба, неудачные операции, чтения через POST, повторы идемпотентных
 * запросов и тексты ошибок.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class JournalHttpCaptureIntegrationTest {

    private static final String DEFAULT_TEAM_ID = "00000000-0000-0000-0000-000000000001";
    private static final long AWAIT_TIMEOUT_SECONDS = 6;
    private static final String PASSWORD = "password123";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private UserActivityRepository activityRepository;
    @Autowired
    private ru.hgd.sdlc.application.project.port.out.ProjectRepository projectRepository;
    @Autowired
    private ApplicationEventPublisher eventPublisher;
    /** Сбой сервера на чтении вызывается падением службы переписки. */
    @SpyBean
    private AssistantChatService chatService;

    @BeforeEach
    void resetJournal() {
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
        // просмотры выключены по умолчанию: каждый сценарий включает их сам и получает событие переключения
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'");
        eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
    }

    @Test
    void denialOnRoutesLeftToServiceCaptureIsJournaledOnceWithTheRequiredRole() throws Exception {
        String adminToken = adminToken();
        String username = newUser(adminToken, null, "DEV");
        String token = login(username, PASSWORD);
        String ownId = findUser(adminToken, username).get("id").asText();

        mockMvc.perform(json(patch("/api/admin/users/" + ownId), token).content("{\"display_name\":\"Myself\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(json(patch("/api/settings/user-activity/auth"), token).content("{\"enabled\":false}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(json(post("/api/settings/api-keys"), token).content("{\"name\":\"key\"}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/app-logs/stream").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/user-activity/export").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/user-activity/summary").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());

        awaitCount(UserActivityType.ACCESS_DENIED, 6);
        List<UserActivityEventEntity> denials = events(UserActivityType.ACCESS_DENIED);
        assertThat(denials).extracting(UserActivityEventEntity::getAction).containsExactlyInAnyOrder(
                "admin.users.update", "settings.user_activity.update", "settings.api_keys.create",
                "app_logs.stream.get", "user_activity.export.get", "user_activity.summary.get");
        assertThat(denials).allSatisfy(event -> {
            assertThat(event.getUserId()).isEqualTo(username);
            assertThat(event.getResult().name()).isEqualTo("DENIED");
            assertThat(event.getStatusCode()).isEqualTo(403);
        });
        UserActivityEventEntity userManagement = byAction(denials, "admin.users.update");
        assertThat(details(userManagement).get("required_role").asText()).isEqualTo("ADMIN");
        assertThat(details(userManagement).get("resource").asText()).isEqualTo("/api/admin/users/{userId}");
        assertThat(details(byAction(denials, "app_logs.stream.get")).get("required_role").asText())
                .isEqualTo("ADMIN, FLOW_CONFIGURATOR");
        // отказ, который записывает и служба, и перехватчик, в журнале один
        assertThat(events(UserActivityType.USER_MUTATION)).isEmpty();
    }

    @Test
    void failedAccountOperationsLeaveTheSameTraceAsTheSuccessfulOnes() throws Exception {
        String adminToken = adminToken();
        String existing = newUser(adminToken, "FLOW_CONFIGURATOR", null);

        // 400: обязательное поле не заполнено
        mockMvc.perform(json(post("/api/admin/users"), adminToken).content("{\"username\":\"" + unique("ab") + "\"}"))
                .andExpect(status().isBadRequest());
        // 404: учётной записи нет
        mockMvc.perform(json(patch("/api/admin/users/" + UUID.randomUUID()), adminToken)
                .content("{\"display_name\":\"Nobody\"}")).andExpect(status().isNotFound());
        // 409: логин занят
        mockMvc.perform(json(post("/api/admin/users"), adminToken).content(objectMapper.writeValueAsString(
                Map.of("username", existing, "display_name", "Duplicate", "password", PASSWORD))))
                .andExpect(status().is4xxClientError());
        // 403: удаление собственной учётной записи
        mockMvc.perform(delete("/api/admin/users/" + findUser(adminToken, "admin").get("id").asText())
                .header("Authorization", "Bearer " + adminToken)).andExpect(status().isForbidden());

        // отказ — то же событие, что успех учётной записи: отбор по типу показывает и неудачные попытки
        List<UserActivityEventEntity> failures = awaitFailedAccountOperations(3);
        assertThat(failures).extracting(UserActivityEventEntity::getAction)
                .containsExactlyInAnyOrder("admin.users.create", "admin.users.create", "admin.users.update");
        assertThat(failures).allSatisfy(event -> {
            assertThat(event.getUserId()).isEqualTo("admin");
            assertThat(event.getEntityType()).isEqualTo("user");
            assertThat(event.getResult().name()).isEqualTo("FAILURE");
            assertThat(event.getStatusCode()).isGreaterThanOrEqualTo(400);
            assertThat(event.getErrorMessage()).isNull();
        });
        assertThat(failures.stream().map(UserActivityEventEntity::getErrorCode).sorted().toList())
                .containsExactly("conflict", "not_found", "validation_error");
        assertThat(failures.stream().map(UserActivityEventEntity::getStatusCode).sorted().toList())
                .containsExactly(400, 404, 409);
        // общим типом изменений учётные записи не записываются
        assertThat(events(UserActivityType.USER_MUTATION)).isEmpty();
        // собственную учётную запись удалить нельзя — это отказ в доступе
        awaitCount(UserActivityType.ACCESS_DENIED, 1);
        assertThat(events(UserActivityType.ACCESS_DENIED)).extracting(UserActivityEventEntity::getAction)
                .containsExactly("admin.users.delete");
        // успешных операций в сценарии нет: единственное удачное изменение учётной записи — создание
        // учётной записи для сценария, и его пишет перехватчик, как и неудачные
        assertThat(events(UserActivityType.ADMIN_USER_CHANGED).stream()
                .filter(event -> event.getUserId().equals("admin")
                        && event.getResult() == ru.hgd.sdlc.domain.useractivity.ActivityResult.SUCCESS)
                .map(UserActivityEventEntity::getAction)).containsExactly("admin.users.create");
    }

    private List<UserActivityEventEntity> awaitFailedAccountOperations(int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        List<UserActivityEventEntity> found = List.of();
        while (System.nanoTime() < deadline) {
            found = events(UserActivityType.ADMIN_USER_CHANGED).stream()
                    .filter(event -> event.getUserId().equals("admin") && event.getAction().startsWith("admin.users.")
                            // успех создания чужой учётной записи — не неудачная операция
                            && event.getResult() != ru.hgd.sdlc.domain.useractivity.ActivityResult.SUCCESS)
                    .toList();
            if (found.size() >= expected) {
                return found;
            }
            Thread.sleep(50);
        }
        fail("fewer than " + expected + " failed account operations within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + events(UserActivityType.ADMIN_USER_CHANGED).stream().map(event -> event.getAction()).toList());
        return null;
    }

    @Test
    void runNotCreatedFromAMissingLaunchProfileIsJournaledAgainstTheProfile() throws Exception {
        String adminToken = adminToken();
        UUID projectId = UUID.randomUUID();
        UUID profileId = UUID.randomUUID();
        java.time.Instant now = java.time.Instant.now();
        projectRepository.save(ru.hgd.sdlc.domain.project.Project.builder().id(projectId).name("Launches")
                .teamId(ru.hgd.sdlc.domain.project.Project.DEFAULT_TEAM_ID)
                .status(ru.hgd.sdlc.domain.project.ProjectStatus.ACTIVE).createdAt(now).updatedAt(now).build());

        mockMvc.perform(json(post("/api/projects/" + projectId + "/launch-profiles/" + profileId + "/runs"), adminToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .content("{\"expected_resource_version\":0}"))
                .andExpect(status().isNotFound());

        awaitCount(UserActivityType.USER_MUTATION, 1);
        UserActivityEventEntity event = events(UserActivityType.USER_MUTATION).get(0);
        assertThat(event.getAction()).isEqualTo("projects.launch_profiles.runs");
        assertThat(event.getResult().name()).isEqualTo("FAILURE");
        // запуска не появилось: идентификатор в пути — профиль запуска, а не запуск
        assertThat(event.getEntityType()).isEqualTo("launch_profile");
        assertThat(event.getEntityId()).isEqualTo(profileId.toString());
        assertThat(event.getProjectId()).isEqualTo(projectId);
    }

    @Test
    void unparseableJsonIsReportedWithTheClientFacingText() throws Exception {
        String adminToken = adminToken();

        mockMvc.perform(json(post("/api/assistant/conversations"), adminToken)
                        .content("{\"context_key\":\"canary-body-value\""))
                .andExpect(status().isBadRequest());
        mockMvc.perform(json(post("/api/assistant/conversations"), adminToken)
                        .content("{\"context_key\":[\"canary-body-value\"]}"))
                .andExpect(status().isBadRequest());

        awaitCount(UserActivityType.USER_MUTATION, 2);
        assertThat(events(UserActivityType.USER_MUTATION)).allSatisfy(event -> {
            assertThat(event.getErrorCode()).isEqualTo("validation_error");
            assertThat(event.getErrorMessage()).isNull();
        });
    }

    @Test
    void postsThatOnlyReadAreJournaledAsViewsNotAsChanges() throws Exception {
        String adminToken = adminToken();
        enableViews(adminToken);

        mockMvc.perform(json(post("/api/flows/validate"), adminToken).content("{\"flow_yaml\":\"canary-yaml-1\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(json(post("/api/flows/validate"), adminToken).content("{\"flow_yaml\":\"canary-yaml-2\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(json(post("/api/settings/mcp-servers/render-preview"), adminToken)
                        .content(objectMapper.writeValueAsString(previewPayload())))
                .andExpect(status().isOk());

        // каждый запрос — своя строка: повторная проверка не объединяется с первой
        awaitCount(UserActivityType.USER_VIEW, 3);
        assertThat(events(UserActivityType.USER_VIEW)).extracting(UserActivityEventEntity::getAction)
                .containsExactlyInAnyOrder("flows.validate", "flows.validate", "settings.mcp_servers.render_preview");
        assertThat(events(UserActivityType.USER_MUTATION)).isEmpty();
        assertThat(events(UserActivityType.ADMIN_SETTINGS_CHANGED)).isEmpty();
        // просмотр — факт без содержимого: YAML из тела запроса в событии нет
        assertThat(events(UserActivityType.USER_VIEW).toString()).doesNotContain("canary-yaml");
    }

    /** Повтор идемпотентной команды — отдельная строка успеха с признаком повтора, а не пропуск. */
    @Test
    void repeatedIdempotentRequestIsJournaledAgainWithTheReplayMark() throws Exception {
        String adminToken = adminToken();
        String flowId = "flow-journal-" + UUID.randomUUID();
        Map<String, Object> flow = new LinkedHashMap<>();
        flow.put("flow_id", flowId);
        flow.put("flow_yaml", minimalFlowYaml(flowId));
        flow.put("resource_version", 0);
        flow.put("coding_agent", "stub");
        flow.put("team_code", "qa");
        flow.put("platform_code", "BACK");
        flow.put("tags", List.of());
        flow.put("flow_kind", "analysis");
        flow.put("risk_level", "low");
        flow.put("scope", "organization");
        flow.put("lifecycle_status", "ACTIVE");
        String body = objectMapper.writeValueAsString(flow);
        String idempotencyKey = UUID.randomUUID().toString();

        for (int attempt = 0; attempt < 2; attempt++) {
            mockMvc.perform(json(post("/api/flows/" + flowId + "/save"), adminToken).header("Idempotency-Key", idempotencyKey)
                            .content(body))
                    .andExpect(status().isOk());
        }

        awaitCount(UserActivityType.USER_MUTATION, 2);
        Thread.sleep(500);
        List<UserActivityEventEntity> saves = events(UserActivityType.USER_MUTATION).stream()
                .filter(event -> event.getAction().equals("flows.save")).toList();
        // два обращения — две строки успеха: выполнение и повтор, который вернул сохранённый ответ
        assertThat(saves).hasSize(2).allSatisfy(event -> assertThat(event.getResult().name()).isEqualTo("SUCCESS"));
        assertThat(saves.stream().filter(this::replayed)).hasSize(1);
    }

    @Test
    void applicationLogStreamIsAViewOfTheLogAndItsDenialIsJournaled() throws Exception {
        String adminToken = adminToken();
        String username = newUser(adminToken, null, "DEV");
        String token = login(username, PASSWORD);
        enableViews(adminToken);
        awaitCount(UserActivityType.ADMIN_AUDIT_TOGGLED, 1);

        mockMvc.perform(get("/api/settings/runtime").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk());
        // на мастере поток открывается для конкретного рабочего узла
        mockMvc.perform(get("/api/app-logs/stream").param("worker_id", "worker_solo").header("Authorization", "Bearer " + adminToken))
                .andExpect(request().asyncStarted());
        mockMvc.perform(get("/api/app-logs/stream").param("worker_id", "worker_solo").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());

        awaitCount(UserActivityType.USER_VIEW, 1);
        // отказ записывается отдельным событием и может прийти в следующем батче
        awaitCount(UserActivityType.ACCESS_DENIED, 1);
        List<UserActivityEventEntity> views = events(UserActivityType.USER_VIEW);
        // чтение раздела настроек — справочник, строк не оставляет: просмотр — только сам поток журнала
        assertThat(views).extracting(UserActivityEventEntity::getAction).containsExactly("app_logs.stream.get");
        UserActivityEventEntity appLog = byAction(views, "app_logs.stream.get");
        assertThat(details(appLog).get("view_kind").asText()).isEqualTo("log");
        assertThat(details(appLog).get("section").asText()).isEqualTo("app-logs");
        assertThat(byAction(events(UserActivityType.ACCESS_DENIED), "app_logs.stream.get").getUserId())
                .isEqualTo(username);
    }

    /** Чтение журнала называет окно (страница, размер, всего строк) и поиск — длиной и отпечатком, без текста. */
    @Test
    void readingTheJournalNamesTheWindowAndTheSearchByFingerprint() throws Exception {
        // свободный поиск открыт только аудитору
        mockMvc.perform(get("/api/user-activity").param("q", "canary search phrase").param("page", "1").param("size", "10")
                        .header("Authorization", "Bearer " + auditorToken()))
                .andExpect(status().isOk());

        awaitCount(UserActivityType.JOURNAL_ACCESSED, 1);
        UserActivityEventEntity event = events(UserActivityType.JOURNAL_ACCESSED).get(0);
        assertThat(event.getAction()).isEqualTo("user_activity.list");
        JsonNode details = details(event);
        assertThat(details.path("q_length").asInt()).isEqualTo("canary search phrase".length());
        assertThat(details.path("q_hash").asText()).matches("[0-9a-f]{16}");
        assertThat(details.path("page").asInt()).isEqualTo(1);
        assertThat(details.path("size").asInt()).isEqualTo(10);
        assertThat(details.path("total").isNumber()).isTrue();
        assertThat(event.getDetailsJson()).doesNotContain("canary search phrase").doesNotContain("\"q\"");
    }

    @Test
    void serverErrorOnReadIsJournaledAsFailedView() throws Exception {
        String adminToken = adminToken();
        enableViews(adminToken);
        awaitCount(UserActivityType.ADMIN_AUDIT_TOGGLED, 1);
        String messages = "/api/assistant/conversations/" + UUID.randomUUID() + "/messages";

        // ошибка клиента (беседы нет) — не просмотр: 404 без строки журнала
        mockMvc.perform(get(messages).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNotFound());

        // ошибка сервера на чтении: служба упала
        doThrow(new IllegalStateException("message store is down")).when(chatService).getMessages(any(), any(), any(), any());
        try {
            mockMvc.perform(get(messages).header("Authorization", "Bearer " + adminToken))
                    .andExpect(status().isInternalServerError());
        } finally {
            reset(chatService);
        }

        awaitCount(UserActivityType.USER_VIEW, 1);
        List<UserActivityEventEntity> views = events(UserActivityType.USER_VIEW);
        // ошибка клиента не оставила строки: неудачное чтение — только ошибка сервера
        assertThat(views).hasSize(1);
        UserActivityEventEntity view = byAction(views, "assistant.conversations.messages");
        assertThat(view.getResult().name()).isEqualTo("FAILURE");
        assertThat(view.getStatusCode()).isEqualTo(500);
        assertThat(view.getErrorCode()).isEqualTo("internal_error");
    }

    // ---------- helpers ----------

    /** Строка помечена как повтор идемпотентной команды ({@code replay: true} в сведениях). */
    private boolean replayed(UserActivityEventEntity event) {
        try {
            return event.getDetailsJson() != null
                    && objectMapper.readTree(event.getDetailsJson()).path("replay").asBoolean(false);
        } catch (JsonProcessingException unreadable) {
            throw new AssertionError(unreadable);
        }
    }

    private void enableViews(String adminToken) throws Exception {
        MvcResult result = mockMvc.perform(json(patch("/api/settings/user-activity/user-view"), adminToken)
                        .content("{\"enabled\":true}"))
                .andExpect(status().isOk()).andReturn();
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).contains("\"enabled\":true");
    }

    private static MockHttpServletRequestBuilder json(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder builder,
                                                      String token) {
        return builder.header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON);
    }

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

    private String auditorToken() {
        return JournalAuditor.token(getClass(), mockMvc, () -> {
            try {
                return login(JournalAuditor.USERNAME, JournalAuditor.PASSWORD);
            } catch (Exception ex) {
                throw new IllegalStateException(ex);
            }
        });
    }

    private String newUser(String adminToken, String globalRole, String teamRole) throws Exception {
        String username = unique(globalRole == null ? "tm" : "gl");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("display_name", "User " + username.substring(2, 8));
        body.put("password", PASSWORD);
        if (globalRole != null) {
            body.put("global_role", globalRole);
        } else {
            body.put("team_role", teamRole);
            body.put("team_id", DEFAULT_TEAM_ID);
        }
        mockMvc.perform(json(post("/api/admin/users"), adminToken).content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated());
        return username;
    }

    private static String unique(String prefix) {
        return prefix + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
    }

    private JsonNode findUser(String adminToken, String username) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/admin/users").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk()).andReturn();
        for (JsonNode user : objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).path("data")) {
            if (username.equals(user.path("username").asText())) {
                return user;
            }
        }
        throw new AssertionError("user not found: " + username);
    }

    private static Map<String, Object> previewPayload() {
        return Map.of(
                "coding_agent", "codex",
                "canonical_name", "github",
                "config", Map.of("connection", Map.of(
                        "type", "LOCAL_COMMAND",
                        "command", "npx",
                        "args", List.of("-y", "@modelcontextprotocol/server-github"))));
    }

    private static String minimalFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Journal Test Flow
                description: Journal capture test
                status: draft
                start_node_id: done
                failure_node_id: done
                fail_on_missing_declared_output: false
                fail_on_missing_expected_mutation: false

                nodes:
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    private List<UserActivityEventEntity> events(UserActivityType type) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
    }

    private JsonNode details(UserActivityEventEntity event) throws Exception {
        return objectMapper.readTree(event.getDetailsJson());
    }

    private static UserActivityEventEntity byAction(List<UserActivityEventEntity> events, String action) {
        return events.stream().filter(event -> action.equals(event.getAction())).findFirst()
                .orElseThrow(() -> new AssertionError("event not found: " + action + " in "
                        + events.stream().map(UserActivityEventEntity::getAction).toList()));
    }

    private void awaitCount(UserActivityType type, int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (events(type).size() >= expected) {
                return;
            }
            Thread.sleep(50);
        }
        fail("fewer than " + expected + " " + type + " events within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + events(type).stream().map(event -> event.getAction() + "/" + event.getUserId() + "/"
                        + event.getResult()).toList());
    }
}
