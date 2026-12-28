package ru.hgd.sdlc.useractivity;

import java.net.URI;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceRoot;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.context.ApplicationContext;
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
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Отказы, которые не оставляли строки: запрос по открытому маршруту, отклонённый проверкой токена;
 * неудача на маршруте, где успех записывает служба, до того, как запрос до неё дошёл; неудачные
 * операции с учётными записями. Всё — на настоящем конвейере, событие читается из таблицы.
 */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class JournalRejectionsCaptureIntegrationTest {

    private static final long AWAIT_TIMEOUT_SECONDS = 6;
    private static final String DEFAULT_TEAM_ID = "00000000-0000-0000-0000-000000000001";

    @Autowired
    private ApplicationContext context;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private OwnedRunCreationRepository ownedRuns;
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

    private String adminToken;
    private UUID gateId;

    @BeforeEach
    void resetJournal() throws Exception {
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'");
        eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
        adminToken = adminToken();
    }

    // ---------- отклонённые колбэки внешних гейтов ----------

    // текст отказа, который получил клиент, журнал не хранит: отказ назван стабильным кодом
    @Test
    void callbackWithAWrongTokenIsJournaledAsAnAnonymousDenialWithACodeInsteadOfTheReasonTheCallerGot() throws Exception {
        UUID runId = callbackGate();

        MvcResult wrongToken = mockMvc.perform(post("/api/external-gates/callback/{runId}/{gateId}", runId, gateId)
                        .header("Authorization", "Bearer not-the-adapter-token").header("User-Agent", "Jenkins/2")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"success\"}"))
                .andExpect(status().isUnauthorized()).andReturn();
        // ответ клиенту тот же, что и без журнала
        assertThat(wrongToken.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains("\"accepted\":false").contains("invalid callback token");

        UserActivityEventEntity denied = await(UserActivityType.ACCESS_DENIED,
                event -> gateId.toString().equals(event.getEntityId()));
        // входа в запросе нет: актёр анонимный, а контекст — адрес и клиент, откуда пришёл вызов
        assertThat(denied.getUserId()).isEqualTo("anonymous");
        assertThat(denied.getOnBehalfOf()).isNull();
        assertThat(denied.getResult()).isEqualTo(ActivityResult.DENIED);
        assertThat(denied.getErrorCode()).isEqualTo("access_denied");
        assertThat(denied.getErrorMessage()).isNull();
        assertThat(denied.getEntityType()).isEqualTo("external_gate");
        assertThat(denied.getStatusCode()).isEqualTo(401);
        assertThat(denied.getHttpMethod()).isEqualTo("POST");
        assertThat(denied.getIp()).isNotBlank();
        assertThat(denied.getUserAgent()).isEqualTo("Jenkins/2");
        assertThat(denied.getRequestId()).isEqualTo(wrongToken.getResponse().getHeader("X-Request-Id"));
        JsonNode deniedDetails = objectMapper.readTree(denied.getDetailsJson());
        // отказ назван кодом; вход сюда — токеном адаптера, а не ролью
        assertThat(deniedDetails.has("reason")).isFalse();
        assertThat(deniedDetails.path("required_role").asText()).isEqualTo("n/a (callback token)");
        assertThat(deniedDetails.path("scope").asText()).isEqualTo("authentication");
        // тело запроса — состояние внешней системы, в событии его нет
        assertThat(denied.getDetailsJson()).doesNotContain("success").doesNotContain("invalid callback token");
    }

    @Test
    void callbackForAnUnknownGateIsJournaledWithItsStatusCode() throws Exception {
        UUID gateId = UUID.randomUUID();

        mockMvc.perform(post("/api/external-gates/callback/{runId}/{gateId}", UUID.randomUUID(), gateId)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"success\"}"))
                .andExpect(status().isNotFound());

        UserActivityEventEntity denied = await(UserActivityType.ACCESS_DENIED,
                event -> gateId.toString().equals(event.getEntityId()));
        assertThat(denied.getUserId()).isEqualTo("anonymous");
        assertThat(denied.getErrorCode()).isEqualTo("http_404");
        assertThat(denied.getErrorMessage()).isNull();
        assertThat(denied.getStatusCode()).isEqualTo(404);
    }

    /** На этой схеме запуск принадлежит зарегистрированному исполнителю: фиксация идёт через владельца. */
    private void saveOwnedRun(RunEntity run) {
        var worker = context.getBeanProvider(WorkerRegistrationSession.class).getIfAvailable();
        String ownerId;
        String workspaceRoot;
        if (worker != null) {
            ownerId = worker.identity().workerId();
            workspaceRoot = worker.workspaceRoot();
        } else {
            ownerId = "journal-fixture-" + UUID.randomUUID();
            var registry = context.getBean(WorkerRegistryRepository.class);
            registry.insertStarting(new WorkerRegistryRepository.Registration(
                    new WorkerRegistryRepository.Identity(ownerId, UUID.randomUUID()),
                    URI.create("http://localhost:8080/internal"), System.getProperty("java.io.tmpdir"), "local", 1));
            workspaceRoot = System.getProperty("java.io.tmpdir");
        }
        run.setWorkspaceRoot(RunWorkspaceRoot.resolve(workspaceRoot, run.getId()).toString());
        String owner = ownerId;
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> ownedRuns.insertRun(run, owner));
    }

    /** Колбэк ждёт выполнения внешнего гейта; адаптера с таким токеном нет — любой токен неверен. */
    private UUID callbackGate() {
        UUID projectId = UUID.randomUUID();
        Instant now = Instant.now();
        jdbcTemplate.update("INSERT INTO projects (id, name, description, team_id, status, created_at, updated_at) "
                + "VALUES (?, 'Callback', '', ?, 'ACTIVE', ?, ?)", projectId, DEFAULT_TEAM_ID,
                java.sql.Timestamp.from(now), java.sql.Timestamp.from(now));
        UUID runId = UUID.randomUUID();
        saveOwnedRun(RunEntity.builder().id(runId).projectId(projectId).targetBranch("main")
                .flowCanonicalName("flow@1.0").flowSnapshotJson("{}").status(RunStatus.WAITING_EXTERNAL_GATE)
                .currentNodeId("gate").featureRequest("callback").createdBy("test").createdAt(now).build());
        jdbcTemplate.update("INSERT INTO external_adapter_config "
                + "(id, project_id, provider_type, display_name, config_yaml, config_sha256, secret_ref, status, created_at, updated_at) "
                + "VALUES ('jenkins@journal', ?, 'jenkins', 'Journal adapter', 'connection: {}', 'sha', 'test-secret', 'ACTIVE', ?, ?)",
                projectId, java.sql.Timestamp.from(now), java.sql.Timestamp.from(now));
        UUID bindingId = UUID.randomUUID();
        gateId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO run_external_gate_binding "
                + "(id, run_id, node_id, adapter_id, config_yaml, config_sha256, binding_source, bound_at) "
                + "VALUES (?, ?, 'gate', 'jenkins@journal', 'connection: {}', 'sha', 'USER_SELECTED', ?)", bindingId, runId,
                java.sql.Timestamp.from(now));
        jdbcTemplate.update("INSERT INTO external_gate_execution "
                + "(id, run_id, node_execution_id, node_id, binding_id, adapter_id, provider_type, "
                + "completion_mode, status, deadline_at, started_at, updated_at, resource_version) "
                + "VALUES (?, ?, ?, 'gate', ?, 'jenkins@journal', 'jenkins', 'CALLBACK', 'WAITING', ?, ?, ?, 0)",
                gateId, runId, UUID.randomUUID(), bindingId, java.sql.Timestamp.from(now.plusSeconds(600)),
                java.sql.Timestamp.from(now), java.sql.Timestamp.from(now));
        return runId;
    }

    // ---------- неудача до службы на маршруте с сервисным захватом ----------

    // каждая попытка создания ключа — одна строка перехватчика: с неразборчивым телом и отклонённая проверкой службы
    @Test
    void apiKeyRequestsAreJournaledOnceEachByTheInterceptor() throws Exception {
        // 400 до службы: тело не разбирается
        mockMvc.perform(json(post("/api/settings/api-keys"), adminToken).content("{\"name\":\"k\",\"allowed_project_ids\":["))
                .andExpect(status().isBadRequest());

        UserActivityEventEntity unreadable = await(UserActivityType.ADMIN_SETTINGS_CHANGED,
                event -> "settings.api_keys.create".equals(event.getAction()));
        assertThat(unreadable.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(unreadable.getStatusCode()).isEqualTo(400);
        assertThat(unreadable.getErrorCode()).isEqualTo("validation_error");
        assertThat(unreadable.getErrorMessage()).isNull();
        assertThat(unreadable.getStatusCode()).isEqualTo(400);
        assertThat(unreadable.getUserId()).isEqualTo("admin");

        // отклонённую проверкой службы попытку пишет тот же перехватчик — второй строкой
        mockMvc.perform(json(post("/api/settings/api-keys"), adminToken).content("{\"name\":\"k\"}"))
                .andExpect(status().isBadRequest());
        settled();
        assertThat(events(UserActivityType.ADMIN_SETTINGS_CHANGED).stream()
                .filter(event -> "settings.api_keys.create".equals(event.getAction())).count()).isEqualTo(2);
        assertThat(events(UserActivityType.USER_MUTATION).stream()
                .filter(event -> "settings.api_keys.create".equals(event.getAction())).count()).isZero();
    }

    @Test
    void rejectedManualScheduleTriggerIsJournaledByTheInterceptor() throws Exception {
        // расписание не существует: в службе запуска ему нечего записать
        UUID scheduleId = UUID.randomUUID();
        mockMvc.perform(post("/api/run-schedules/{scheduleId}/trigger", scheduleId).header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isNotFound());

        UserActivityEventEntity unknown = await(UserActivityType.USER_MUTATION,
                event -> "run_schedules.trigger".equals(event.getAction()) && scheduleId.toString().equals(event.getEntityId()));
        assertThat(unknown.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(unknown.getStatusCode()).isEqualTo(404);
        assertThat(unknown.getErrorCode()).isEqualTo("not_found");
        assertThat(unknown.getEntityType()).isEqualTo("run_schedule");
        assertThat(unknown.getUserId()).isEqualTo("admin");

        // отказ записан один раз: службе запуска нечего было записывать, писал перехватчик
        settled();
        assertThat(events(UserActivityType.USER_MUTATION).stream()
                .filter(event -> "run_schedules.trigger".equals(event.getAction())).count()).isEqualTo(1);
    }

    // ---------- неудачные операции с учётными записями и коды ошибок ----------

    @Test
    void failedAccountOperationsAreJournaledWithTheTypeOfTheSuccessfulOnes() throws Exception {
        String adminId = findUser("admin").path("id").asText();
        String existing = newUser("acc" + UUID.randomUUID().toString().substring(0, 8));
        // 409: логин занят
        mockMvc.perform(json(post("/api/admin/users"), adminToken).content(objectMapper.writeValueAsString(new LinkedHashMap<>(
                Map.of("username", existing, "display_name", "Duplicate", "password", "password123")))))
                .andExpect(status().isConflict());
        // 400: пароль не проходит проверку
        mockMvc.perform(json(put("/api/admin/users/{userId}/password", adminId), adminToken).content("{\"password\":\"1\"}"))
                .andExpect(status().isBadRequest());

        UserActivityEventEntity duplicate = await(UserActivityType.ADMIN_USER_CHANGED,
                event -> "admin.users.create".equals(event.getAction()) && Integer.valueOf(409).equals(event.getStatusCode()));
        assertThat(duplicate.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(duplicate.getErrorCode()).isEqualTo("conflict");
        assertThat(duplicate.getEntityType()).isEqualTo("user");
        assertThat(duplicate.getUserId()).isEqualTo("admin");
        UserActivityEventEntity weakPassword = await(UserActivityType.ADMIN_USER_CHANGED,
                event -> "admin.users.password".equals(event.getAction()));
        assertThat(weakPassword.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(weakPassword.getStatusCode()).isEqualTo(400);
        assertThat(weakPassword.getErrorCode()).isEqualTo("validation_error");
        assertThat(weakPassword.getEntityId()).isEqualTo(adminId);
        // одним типом события с успехом: отбор по нему показывает и неудачные попытки
        settled();
        assertThat(events(UserActivityType.ADMIN_USER_CHANGED).stream()
                .filter(event -> Integer.valueOf(409).equals(event.getStatusCode())).map(UserActivityEventEntity::getAction))
                .contains("admin.users.create");
    }

    @Test
    void capturedFailuresCarryTheMachineCodesTheClientGets() throws Exception {
        // 400: обязательное поле
        mockMvc.perform(json(post("/api/projects"), adminToken).content("{\"name\":\" \"}"))
                .andExpect(status().isBadRequest());
        // 404: проекта нет
        mockMvc.perform(json(patch("/api/projects/{projectId}", UUID.randomUUID()), adminToken).content("{\"name\":\"Nobody\"}"))
                .andExpect(status().isNotFound());
        // 415: тип содержимого не поддерживается
        mockMvc.perform(post("/api/projects").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.TEXT_PLAIN).content("name=x"))
                .andExpect(status().isUnsupportedMediaType());

        assertThat(codeOf("projects.create", 400)).isEqualTo("validation_error");
        assertThat(codeOf("projects.update", 404)).isEqualTo("not_found");
        assertThat(codeOf("projects.create", 415)).isEqualTo("unsupported_media_type");
    }

    @Test
    void catalogueRepairIsJournaledAsAChangeOfTheCatalogue() throws Exception {
        MvcResult repaired = mockMvc.perform(json(put("/api/settings/catalog/repair"), adminToken).content("{\"mode\":\"x\"}"))
                .andExpect(status().is4xxClientError()).andReturn();

        UserActivityEventEntity event = await(UserActivityType.USER_MUTATION,
                candidate -> "settings.catalog.repair.update".equals(candidate.getAction()));
        assertThat(event.getEntityType()).isEqualTo("catalog");
        assertThat(event.getEntityId()).isEqualTo("catalog");
        assertThat(event.getResult()).isEqualTo(ActivityResult.FAILURE);
        assertThat(event.getStatusCode()).isEqualTo(repaired.getResponse().getStatus());
        assertThat(event.getErrorCode()).isEqualTo("validation_error");
        // клиент получает текст ошибки, журнал — только стабильный код
        assertThat(objectMapper.readTree(repaired.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("error").path("message").asText()).isNotBlank();
        assertThat(event.getErrorMessage()).isNull();
    }

    // ---------- helpers ----------

    private String codeOf(String action, int status) throws InterruptedException {
        return await(UserActivityType.USER_MUTATION,
                event -> action.equals(event.getAction()) && Integer.valueOf(status).equals(event.getStatusCode())).getErrorCode();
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

    private String newUser(String username) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("display_name", "Journal User");
        body.put("password", "password123");
        body.put("global_role", "FLOW_CONFIGURATOR");
        mockMvc.perform(json(post("/api/admin/users"), adminToken).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated());
        return username;
    }

    private JsonNode findUser(String username) throws Exception {
        MvcResult result = mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/admin/users").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk()).andReturn();
        for (JsonNode user : objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).path("data")) {
            if (username.equals(user.path("username").asText())) {
                return user;
            }
        }
        throw new AssertionError("user not found: " + username);
    }

    private List<UserActivityEventEntity> events(UserActivityType type) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
    }

    private UserActivityEventEntity await(UserActivityType type, Predicate<UserActivityEventEntity> criteria)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        List<UserActivityEventEntity> seen = List.of();
        while (System.nanoTime() < deadline) {
            seen = events(type);
            for (UserActivityEventEntity event : seen) {
                if (criteria.test(event)) {
                    return event;
                }
            }
            Thread.sleep(50);
        }
        fail("no " + type + " event within " + AWAIT_TIMEOUT_SECONDS + "s; found "
                + events(type).stream().map(event -> event.getAction() + "/" + event.getStatusCode()).toList());
        return null;
    }

    private static void settled() throws InterruptedException {
        Thread.sleep(700);
    }
}
