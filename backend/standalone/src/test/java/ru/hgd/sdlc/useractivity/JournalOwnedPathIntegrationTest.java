package ru.hgd.sdlc.useractivity;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.application.useractivity.service.UserActivityWriter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Журнал действий на пути исполнителя (owned): создание запуска, команды гейту и решения по
 * ревью идут через {@code OperationGateway}, ручной запуск по расписанию — через подготовку
 * запуска на исполнителе. Запрос идёт через настоящий конвейер, событие читается из таблицы.
 */
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
class JournalOwnedPathIntegrationTest extends RuntimeIntegrationTestBase {

    private static final Duration AWAIT = Duration.ofSeconds(8);
    private static final Duration RUN_TIMEOUT = Duration.ofSeconds(30);

    @Value("${hgsdlc.worker.workspace-root}")
    private Path workerWorkspace;

    @Autowired
    private UserActivityRepository activityRepository;
    @Autowired
    private UserActivityWriter writer;
    @Autowired
    private ApplicationEventPublisher eventPublisher;

    private String token;
    private String adminToken;
    private Project project;
    private FlowVersion flow;
    /** Владелец продукта и рецензент команды, в которой лежит запуск с согласованием. */
    private String poToken;
    private String qaToken;

    @BeforeEach
    void setUp() throws Exception {
        // схема исполнителя не содержит части таблиц прежних фикстур: общая очистка неприменима, сценарии различаются уникальными именами
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
        jdbcTemplate.update("DELETE FROM system_settings WHERE setting_key LIKE 'audit.user_activity.%'");
        eventPublisher.publishEvent(new UserActivitySettingsChangedEvent());
        var remoteRepo = initGitRemoteRepoOnce();
        String repoUrl = remoteRepo.toUri().toString();
        configureRuntime(workerWorkspace, repoUrl);
        awaitWorkerSettingsApplied("worker_solo");
        token = loginFresh("test", "test");
        adminToken = loginFresh("admin", "admin");
        project = createProject(repoUrl);
        String flowId = "journal-owned-" + UUID.randomUUID();
        flow = createPublishedFlow(flowId, terminalFlowFixtureYaml(flowId), "complete");
    }

    /** Незавершённый запуск блокирует следующий запуск той же ветки: каждый сценарий оставляет запуск завершённым. */
    @AfterEach
    void finishRuns() throws Exception {
        cancelUnfinishedRuns();
        long deadline = System.currentTimeMillis() + RUN_TIMEOUT.toMillis();
        while (System.currentTimeMillis() < deadline && !unfinishedRuns().isEmpty()) {
            Thread.sleep(100);
        }
    }

    // ---------- повтор идемпотентного запроса ----------

    /**
     * Команда создания запуска идёт через {@code @Idempotent}-совет контрольной плоскости: повторенный
     * запрос он помечает, и журнал пишет его отдельной строкой с признаком повтора — хранилище квитанций
     * журнал не читает.
     */
    @Test
    void runCreationRepeatedWithTheSameKeyIsJournaledWithTheReplayMark() throws Exception {
        for (String route : List.of("/api/runs", "/api/projects/" + project.getId() + "/runs")) {
            Map<String, Object> payload = new LinkedHashMap<>();
            if (route.equals("/api/runs")) {
                payload.put("project_id", project.getId());
            }
            payload.put("flow_canonical_name", flow.getCanonicalName());
            payload.put("feature_request", "Journal me");
            payload.put("ai_session_mode", "isolated_attempt_sessions");
            payload.put("publish_mode", "local");
            String body = objectMapper.writeValueAsString(payload);
            String key = UUID.randomUUID().toString();

            UUID runId = UUID.fromString(created(post(route), token, body, key).path("run_id").asText());
            // клиент повторил запрос с тем же ключом и телом: ответ сохранённый, нового запуска нет
            assertThat(created(post(route), token, body, key).path("run_id").asText()).isEqualTo(runId.toString());

            // два обращения — две строки: выполнение без признака, повтор — с признаком
            assertThat(awaitMutations(event -> runId.toString().equals(event.getEntityId())))
                    .hasSize(2).filteredOn(JournalOwnedPathIntegrationTest::replayed).hasSize(1);
            waitForRunStatus(runId, RUN_TIMEOUT, RunStatus.COMPLETED, RunStatus.FAILED, RunStatus.CANCELLED);
        }
    }

    /** То же для запуска из профиля: повтор с признаком, действие то же. */
    @Test
    void profileRunCreationRepeatedWithTheSameKeyIsJournaledWithTheReplayMark() throws Exception {
        JsonNode profile = created(put("/api/projects/{projectId}/launch-profiles", project.getId()), token,
                objectMapper.writeValueAsString(Map.of("name", "shared-profile", "flow_canonical_name",
                        flow.getCanonicalName(), "flow_repository_alias", "main", "publish_mode", "local",
                        "gate_mode", "require_all_gates", "external_gate_bindings", Map.of())), null);
        MvcResult access = mockMvc.perform(put("/api/projects/{projectId}/launch-profiles/{profileId}/product-owner-access",
                        project.getId(), profile.path("id").asText()).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of(
                                "shared_with_product_owner", true, "product_owner_repository_alias", "main",
                                "expected_resource_version", profile.path("resource_version").asLong()))))
                .andExpect(status().isOk()).andReturn();
        // выдача доступа меняет версию профиля: запуск идёт по новой версии
        long version = data(access).path("resource_version").asLong();
        String route = "/api/projects/" + project.getId() + "/launch-profiles/" + profile.path("id").asText() + "/runs";
        String body = objectMapper.writeValueAsString(Map.of("feature_request", "From profile",
                "expected_resource_version", version));
        String key = UUID.randomUUID().toString();

        UUID runId = UUID.fromString(created(post(route), token, body, key).path("run_id").asText());
        assertThat(created(post(route), token, body, key).path("run_id").asText()).isEqualTo(runId.toString());

        List<UserActivityEventEntity> rows = awaitMutations(event -> runId.toString().equals(event.getEntityId()));
        assertThat(rows).hasSize(2).extracting(UserActivityEventEntity::getAction)
                .containsOnly("projects.launch_profiles.runs");
        assertThat(rows.stream().filter(JournalOwnedPathIntegrationTest::replayed)).hasSize(1);
    }

    /**
     * Внешний запуск идёт под ключом API: признака повтора запрос не получает (совет ставит его только
     * команде учётной записи), и журнал пишет оба обращения как выполненные.
     */
    @Test
    void externalLaunchRepeatedWithTheSameKeyIsJournaledTwice() throws Exception {
        String apiKey = apiKeyFor(project.getId());
        String body = objectMapper.writeValueAsString(Map.of("project_id", project.getId(),
                "flow_canonical_name", flow.getCanonicalName(), "feature_request", "External launch",
                "publish_mode", "local"));
        String key = UUID.randomUUID().toString();

        UUID runId = UUID.fromString(data(launchExternal(apiKey, body, key)).path("run_id").asText());
        assertThat(data(launchExternal(apiKey, body, key)).path("run_id").asText()).isEqualTo(runId.toString());

        assertThat(awaitMutations(event -> runId.toString().equals(event.getEntityId()))).hasSize(2)
                .noneMatch(JournalOwnedPathIntegrationTest::replayed);
    }

    // ---------- контекст создания запуска ----------

    /**
     * Все четыре маршрута создания запуска пишут одно и то же: созданный запуск (идентификатор из
     * ответа), проект, сценарий и режимы, которые назвало тело. Имена действий разные (контракт
     * сценариев интерфейса), объект и контекст — одни. Текст задачи и состояние созданного запуска
     * журнал не читает.
     */
    @Test
    void runCreationCarriesTheLaunchContextOnEveryRoute() throws Exception {
        JsonNode profile = created(put("/api/projects/{projectId}/launch-profiles", project.getId()), token,
                objectMapper.writeValueAsString(Map.of("name", "context-profile", "flow_canonical_name",
                        flow.getCanonicalName(), "flow_repository_alias", "main", "publish_mode", "local",
                        "gate_mode", "skip_all_gates", "external_gate_bindings", Map.of())), null);
        MvcResult access = mockMvc.perform(put("/api/projects/{projectId}/launch-profiles/{profileId}/product-owner-access",
                        project.getId(), profile.path("id").asText()).header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of(
                                "shared_with_product_owner", true, "product_owner_repository_alias", "main",
                                "expected_resource_version", profile.path("resource_version").asLong()))))
                .andExpect(status().isOk()).andReturn();
        long profileVersion = data(access).path("resource_version").asLong();
        String apiKey = apiKeyFor(project.getId());

        String consoleBody = objectMapper.writeValueAsString(Map.of("project_id", project.getId(),
                "flow_canonical_name", flow.getCanonicalName(), "feature_request", "Journal me",
                "work_branch", "feature/journal-context", "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local"));
        UUID consoleRun = UUID.fromString(created(post("/api/runs"), token, consoleBody,
                UUID.randomUUID().toString()).path("run_id").asText());
        UserActivityEventEntity console = launchContext(consoleRun, "runs.create", false);
        // рабочую ветку и текст задачи журнал не читает
        assertThat(console.getDetailsJson()).doesNotContain("work_branch").doesNotContain("Journal me");
        waitForRunStatus(consoleRun, RUN_TIMEOUT, RunStatus.COMPLETED, RunStatus.FAILED, RunStatus.CANCELLED);

        String productBody = objectMapper.writeValueAsString(Map.of("flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Journal me", "ai_session_mode", "isolated_attempt_sessions", "publish_mode", "local"));
        UUID productRun = UUID.fromString(created(post("/api/projects/{projectId}/runs", project.getId()), token, productBody,
                UUID.randomUUID().toString()).path("run_id").asText());
        launchContext(productRun, "projects.runs", true);
        waitForRunStatus(productRun, RUN_TIMEOUT, RunStatus.COMPLETED, RunStatus.FAILED, RunStatus.CANCELLED);

        String fromProfile = objectMapper.writeValueAsString(Map.of("feature_request", "From profile",
                "expected_resource_version", profileVersion));
        UUID profileRun = UUID.fromString(created(post("/api/projects/" + project.getId() + "/launch-profiles/"
                + profile.path("id").asText() + "/runs"), token, fromProfile, UUID.randomUUID().toString())
                .path("run_id").asText());
        UserActivityEventEntity fromProfileEvent = launchContext(profileRun, "projects.launch_profiles.runs", true, false, false);
        // профиль, из которого запустили, назван, хотя объект события — запуск
        assertThat(details(fromProfileEvent).path("launch_profile_id").asText()).isEqualTo(profile.path("id").asText());
        assertThat(fromProfileEvent.getDetailsJson()).doesNotContain("From profile");
        waitForRunStatus(profileRun, RUN_TIMEOUT, RunStatus.COMPLETED, RunStatus.FAILED, RunStatus.CANCELLED);

        String externalBody = objectMapper.writeValueAsString(Map.of("project_id", project.getId(),
                "flow_canonical_name", flow.getCanonicalName(), "feature_request", "External launch", "publish_mode", "local"));
        UUID externalRun = UUID.fromString(data(launchExternal(apiKey, externalBody, UUID.randomUUID().toString()))
                .path("run_id").asText());
        // внешний API режим сеанса не принимает: в теле только источник публикации
        UserActivityEventEntity external = launchContext(externalRun, "runs.launch.create", false, true, false);
        assertThat(external.getOnBehalfOf()).startsWith("api_key:");
        assertThat(external.getDetailsJson()).doesNotContain("External launch");
        waitForRunStatus(externalRun, RUN_TIMEOUT, RunStatus.COMPLETED, RunStatus.FAILED, RunStatus.CANCELLED);
    }

    /** Режим отладки — факт тела: режимы запуска журнал читает из тела, а не из созданного запуска. */
    @Test
    void runCreatedInDebugModeNamesTheDebugModeOfTheBody() throws Exception {
        UUID runId = UUID.fromString(created(post("/api/runs"), token, objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(), "flow_canonical_name", flow.getCanonicalName(), "feature_request", "Debug me",
                "ai_session_mode", "isolated_attempt_sessions", "publish_mode", "local", "debug_mode", true)),
                UUID.randomUUID().toString()).path("run_id").asText());

        JsonNode details = details(awaitMutations(event -> runId.toString().equals(event.getEntityId())).get(0));
        assertThat(details.path("debug_mode").asBoolean()).isTrue();
        assertThat(details.path("flow_canonical_name").asText()).isEqualTo(flow.getCanonicalName());
        // источник запуска знает только служба: в событии перехватчика его нет
        assertThat(details.has("launch_source")).isFalse();
        waitForRunStatus(runId, RUN_TIMEOUT, RunStatus.COMPLETED, RunStatus.FAILED, RunStatus.CANCELLED);
    }

    /** Неудачное создание запуска остаётся попыткой с известным источником, сценарием и проектом — запуска нет. */
    @Test
    void failedRunCreationKeepsTheAttemptedContext() throws Exception {
        String missingFlow = "journal-missing-" + UUID.randomUUID() + "@9.9";
        mockMvc.perform(post("/api/runs").header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString()).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("project_id", project.getId(),
                                "flow_canonical_name", missingFlow, "feature_request", "Journal me",
                                "ai_session_mode", "isolated_attempt_sessions", "publish_mode", "local"))))
                .andExpect(status().is4xxClientError());

        List<UserActivityEventEntity> failures = awaitMutations(event -> "runs.create".equals(event.getAction())
                && "FAILURE".equals(event.getResult().name()));
        for (UserActivityEventEntity event : failures) {
            JsonNode details = details(event);
            if (!missingFlow.equals(details.path("flow").asText(details.path("flow_canonical_name").asText()))) {
                continue;
            }
            assertThat(event.getEntityType()).isEqualTo("run");
            assertThat(event.getProjectId()).isEqualTo(project.getId());
            // название объекта — сценарий, который пытались запустить
            assertThat(event.getEntityTitleSnapshot()).isEqualTo(missingFlow);
            assertThat(details.path("launch_source").asText()).isEqualTo("run_console");
            assertThat(event.getDetailsJson()).doesNotContain("Journal me");
            return;
        }
        throw new AssertionError("no failed runs.create event for " + missingFlow + "; found " + failures.size());
    }

    /** Контекст создания запуска; {@code projectInPath} — маршрут проекта (иначе проект называет только тело). */
    private UserActivityEventEntity launchContext(UUID runId, String action, boolean projectInPath) throws Exception {
        return launchContext(runId, action, projectInPath, true, true);
    }

    /** То же; {@code flowInBody} — называет ли тело сценарий (запуск из профиля не называет), {@code sessionModeInBody} — режим сеанса. */
    private UserActivityEventEntity launchContext(UUID runId, String action, boolean projectInPath, boolean flowInBody,
                                                  boolean sessionModeInBody) throws Exception {
        UserActivityEventEntity event = awaitMutations(candidate -> runId.toString().equals(candidate.getEntityId())).get(0);
        assertThat(event.getAction()).isEqualTo(action);
        assertThat(event.getEntityType()).isEqualTo("run");
        assertThat(event.getEntityId()).isEqualTo(runId.toString());
        assertThat(event.getEntityTitleSnapshot()).isNull();
        assertThat(event.getResult().name()).isEqualTo("SUCCESS");
        JsonNode details = details(event);
        if (flowInBody) {
            assertThat(details.path("flow_canonical_name").asText()).isEqualTo(flow.getCanonicalName());
            assertThat(details.path("publish_mode").asText()).isEqualTo("local");
        } else {
            // сценарий и режимы знает профиль: тело запуска из профиля их не называет
            assertThat(details.has("flow_canonical_name")).isFalse();
            assertThat(details.has("publish_mode")).isFalse();
        }
        if (sessionModeInBody) {
            assertThat(details.path("ai_session_mode").asText()).isEqualTo("isolated_attempt_sessions");
        } else {
            assertThat(details.has("ai_session_mode")).isFalse();
        }
        if (projectInPath) {
            assertThat(event.getProjectId()).isEqualTo(project.getId());
        } else {
            // в пути проекта нет: его называет идентификатор из тела, справочник журнал не читает
            assertThat(details.path("project_id").asText()).isEqualTo(project.getId().toString());
            // идентификатор из тела — факт запроса: он же заполняет ссылку события на проект
            assertThat(event.getProjectId()).isEqualTo(project.getId());
        }
        // идентификатор запуска — объект события; из строки запуска журнал не берёт ничего
        assertThat(details.has("run_id")).isFalse();
        assertThat(details.has("status")).isFalse();
        assertThat(details.has("launch_source")).isFalse();
        assertThat(details.has("work_branch")).isFalse();
        assertThat(details.has("target_branch")).isFalse();
        return event;
    }

    /** Комментарий решения по гейту — свободный текст: журнал его не читает, в событии остаётся только решение. */
    @Test
    void gateDecisionCommentIsNotStoredWithTheDecision() throws Exception {
        UUID approvedRun = createRunViaApi(token, project.getId(),
                publicationFlow("journal-comment-" + UUID.randomUUID()), "Approve me");
        GateInstanceEntity approval = waitForGateStatus(approvedRun, RUN_TIMEOUT, GateStatus.AWAITING_ASSIGNEE_DECISION);
        String comment = "v2 decision. json={\"token\": \"canary-json-token\", \"password\": \"canary-strpw\"}"
                + " bare \"cookie\": \"canary-cookie-value\" done\n2026-12-17T10:00:00Z;DELETE;admin;ok;";

        assertThat(send(token, "/api/gates/" + approval.getId() + "/approve", objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", approval.getResourceVersion(), "comment", comment,
                "reviewed_artifact_version_ids", List.of())), UUID.randomUUID().toString())).isBetween(200, 299);

        UserActivityEventEntity event = awaitMutations(candidate -> "gates.approve".equals(candidate.getAction())
                && approval.getId().toString().equals(candidate.getEntityId())).get(0);
        assertThat(details(event).path("decision").asText()).isEqualTo("APPROVE");
        // ни секреты комментария, ни остальной его текст — ни маскированным, ни как есть
        assertThat(details(event).has("comment")).isFalse();
        assertThat(String.valueOf(event.getDetailsJson())).doesNotContain("canary-").doesNotContain("v2 decision")
                .doesNotContain("2026-12-17").doesNotContain("[redacted]");
        waitForRunStatus(approvedRun, RUN_TIMEOUT, RunStatus.COMPLETED, RunStatus.FAILED, RunStatus.CANCELLED);
    }

    /**
     * Команда гейта читает ключ идемпотентности сама, минуя {@code @Idempotent}-совет: признака повтора
     * на запросе нет, и повторенное обращение остаётся в журнале второй строкой успеха.
     */
    @Test
    void gateDecisionRepeatedWithTheSameKeyIsJournaledTwice() throws Exception {
        UUID approvedRun = createRunViaApi(token, project.getId(), publicationFlow("journal-approve-" + UUID.randomUUID()),
                "Approve me");
        GateInstanceEntity approval = waitForGateStatus(approvedRun, RUN_TIMEOUT, GateStatus.AWAITING_ASSIGNEE_DECISION);
        String route = "/api/gates/" + approval.getId() + "/approve";
        String body = objectMapper.writeValueAsString(Map.of("expected_gate_version", approval.getResourceVersion(),
                "comment", "Approved", "reviewed_artifact_version_ids", List.of()));
        String key = UUID.randomUUID().toString();

        int accepted = send(token, route, body, key);
        assertThat(send(token, route, body, key)).as("status of the repeated approval").isEqualTo(accepted);

        // два обращения — две строки успеха, ни одна не помечена повтором: признака повтора на запросе нет
        assertThat(awaitMutations(event -> "gates.approve".equals(event.getAction()))).hasSize(2)
                .noneMatch(JournalOwnedPathIntegrationTest::replayed)
                .allSatisfy(event -> {
                    assertThat(event.getEntityId()).isEqualTo(approval.getId().toString());
                    assertThat(event.getResult().name()).isEqualTo("SUCCESS");
                });
        waitForRunStatus(approvedRun, RUN_TIMEOUT, RunStatus.COMPLETED, RunStatus.FAILED, RunStatus.CANCELLED);

        // возврат на доработку нужен узел, к которому можно вернуться: перед согласованием стоит шаг исполнителя
        String reworkFlowId = "journal-rework-" + UUID.randomUUID();
        UUID reworkedRun = createRunViaApi(token, project.getId(), createPublishedFlow(reworkFlowId, """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Rework
                status: published
                start_node_id: work
                nodes:
                  - id: work
                    title: Work
                    type: command
                    checkpoint_before_run: true
                    execution_context: []
                    instruction: echo "rework" >> main/README.md
                    on_success: {transition: review}
                    on_failure: {transition: complete}
                  - id: review
                    title: Review
                    type: human_approval
                    execution_context: []
                    instruction: Review changes.
                    assignee: TEAM_MEMBER
                    on_approve: {transition: complete}
                    on_rework: {transition: work}
                  - id: complete
                    title: Complete
                    type: terminal
                    execution_context: []
                """.formatted(reworkFlowId, reworkFlowId), "work").getCanonicalName(), "Rework me");
        GateInstanceEntity rework = waitForGateStatus(reworkedRun, RUN_TIMEOUT, GateStatus.AWAITING_ASSIGNEE_DECISION);
        String reworkBody = objectMapper.writeValueAsString(Map.of("expected_gate_version", rework.getResourceVersion(),
                "comment", "Do it again", "instruction", "Implement requested changes", "keep_changes", true,
                "session_policy", "new_session", "reviewed_artifact_version_ids", List.of()));
        assertThat(send(token, "/api/gates/" + rework.getId() + "/request-rework", reworkBody, key)).isBetween(200, 299);
        assertThat(send(token, "/api/gates/" + rework.getId() + "/request-rework", reworkBody, key)).isBetween(200, 299);

        // тот же ключ снова — сохранённый ответ и вторая строка без признака повтора: ни одна не пропущена
        assertThat(awaitMutations(event -> "gates.request_rework".equals(event.getAction()))).hasSize(2)
                .noneMatch(JournalOwnedPathIntegrationTest::replayed);
    }

    /** Повтор подачи с тем же ключом: сохранённый ответ и вторая строка успеха — команда вне идемпотентного совета. */
    @Test
    void gateInputRepeatedWithTheSameKeyIsJournaledTwice() throws Exception {
        String flowId = "journal-input-" + UUID.randomUUID();
        FlowVersion input = createPublishedFlow(flowId, """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Input
                status: published
                start_node_id: draft
                failure_node_id: complete
                nodes:
                  - id: draft
                    title: Draft
                    type: command
                    checkpoint_before_run: true
                    execution_context: []
                    instruction: echo "draft input" > main/input.md
                    produced_artifacts:
                      - scope: run
                        path: input.md
                        required: true
                    expected_mutations: []
                    on_success: {transition: answer}
                    on_failure: {transition: complete}
                  - id: answer
                    title: Answer
                    type: human_input
                    execution_context:
                      - type: artifact_ref
                        node_id: draft
                        path: input.md
                        scope: run
                        required: true
                        modifiable: true
                        transfer_mode: by_ref
                    instruction: Fill in the answer and submit.
                    produced_artifacts:
                      - scope: run
                        path: input.md
                        required: true
                    expected_mutations: []
                    on_submit: {transition: complete}
                    on_rework: {transition: draft}
                    allowed_roles: [FLOW_CONFIGURATOR]
                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId), "draft");
        UUID runId = launch(token, project.getId(), input.getCanonicalName(), "Input please");
        GateInstanceEntity gate = waitForGateStatus(runId, RUN_TIMEOUT, GateStatus.AWAITING_INPUT);
        String route = "/api/gates/" + gate.getId() + "/submit-input";
        String body = objectMapper.writeValueAsString(Map.of("expected_gate_version", gate.getResourceVersion(),
                "comment", "Here it is", "artifacts", List.of(Map.of("artifact_key", "input", "path", "input.md",
                        "scope", "run", "content_base64", encodeBase64("answered input")))));
        String key = UUID.randomUUID().toString();

        int accepted = send(token, route, body, key);
        assertThat(send(token, route, body, key)).as("status of the repeated submission").isEqualTo(accepted);

        assertThat(awaitMutations(event -> "gates.submit_input".equals(event.getAction()))).hasSize(2)
                .allSatisfy(event -> assertThat(event.getEntityId()).isEqualTo(gate.getId().toString()));
    }

    /**
     * Ключ в теле ({@code client_request_id}) идемпотентный совет не видит: повторенные решение, комментарий
     * и ответ возвращают сохранённый результат и остаются в журнале вторыми строками.
     */
    @Test
    void reviewDecisionCommentAndReplyRepeatedWithTheSameKeyAreJournaledTwice() throws Exception {
        GateInstanceEntity decided = reviewGate();
        String route = "/api/runtime/gates/" + decided.getId();
        startReview(route);
        String decision = objectMapper.writeValueAsString(Map.of("expected_cycle_version", cycleVersion(route),
                "reviewer_role", "QA", "verdict", "REWORK", "client_request_id", UUID.randomUUID().toString()));

        assertThat(send(qaToken, route + "/review-decision", decision, null)).isEqualTo(200);
        assertThat(send(qaToken, route + "/review-decision", decision, null)).isEqualTo(200);
        assertThat(awaitMutations(event -> "runtime.gates.review_decision".equals(event.getAction()))).hasSize(2);

        // комментарий без контекста кода и ответ на него: тот же ключ — сохранённый ответ, две строки
        finishRun(decided.getRunId());
        route = "/api/runtime/gates/" + reviewGate().getId();
        startReview(route);
        String comment = objectMapper.writeValueAsString(Map.of("body", "general feedback",
                "client_request_id", UUID.randomUUID().toString()));
        MvcResult first = mockMvc.perform(post(route + "/review-comments").header("Authorization", "Bearer " + qaToken)
                .contentType(MediaType.APPLICATION_JSON).content(comment)).andExpect(status().isOk()).andReturn();
        assertThat(send(qaToken, route + "/review-comments", comment, null)).isEqualTo(200);
        assertThat(awaitMutations(event -> "runtime.gates.review_comments".equals(event.getAction()))).hasSize(2);

        String reply = objectMapper.writeValueAsString(Map.of("body", "general reply",
                "client_request_id", UUID.randomUUID().toString()));
        String replyRoute = route + "/review-comments/" + data(first).path("id").asText() + "/replies";
        assertThat(send(poToken, replyRoute, reply, null)).isEqualTo(200);
        assertThat(send(poToken, replyRoute, reply, null)).isEqualTo(200);
        assertThat(awaitMutations(event -> "runtime.gates.review_comments.replies".equals(event.getAction()))).hasSize(2);
    }

    // ---------- расписание ----------

    /** Сохранение расписания с иной привязкой гейта — событие без разницы: имя привязки и сценария журнал не читает. */
    @Test
    void scheduleExternalGateBindingsChangeAloneIsJournaled() throws Exception {
        String flowId = "journal-gate-flow-" + UUID.randomUUID();
        FlowVersion gateFlow = createPublishedFlow(flowId, externalGateFlowYaml(flowId), "gate-step");
        for (String adapterId : List.of("jenkins@first", "jenkins@selected")) {
            jdbcTemplate.update("""
                    INSERT INTO external_adapter_config (
                        id, project_id, provider_type, display_name, config_yaml, config_sha256,
                        secret_ref, status, created_at, updated_at
                    ) VALUES (?, ?, 'jenkins', ?, ?, 'test-sha', 'test-secret', 'ACTIVE', ?, ?)
                    """, adapterId, project.getId(), adapterId,
                    "connection:\n  baseUrl: http://127.0.0.1:1\n  username: test\njob:\n  path: test\n",
                    Instant.now(), Instant.now());
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("project_id", project.getId());
        body.put("target_branch", "main");
        body.put("flow_canonical_name", gateFlow.getCanonicalName());
        body.put("feature_request", "Scheduled launch");
        body.put("ai_session_mode", "isolated_attempt_sessions");
        body.put("publish_mode", "local");
        body.put("cron_expr", "0 */30 * * * *");
        body.put("timezone", "UTC");
        body.put("overlap_strategy", "skip");
        body.put("external_gate_bindings", Map.of("gate-step", "jenkins@first"));
        UUID scheduleId = UUID.fromString(created(post("/api/run-schedules"), token, objectMapper.writeValueAsString(body),
                null).path("id").asText());

        // меняется только привязка гейта к адаптеру
        body.put("external_gate_bindings", Map.of("gate-step", "jenkins@selected"));
        created(patch("/api/run-schedules/{scheduleId}", scheduleId), token, objectMapper.writeValueAsString(body), null);

        List<UserActivityEventEntity> updates = awaitMutations(event -> "run_schedules.update".equals(event.getAction())
                && scheduleId.toString().equals(event.getEntityId()));
        assertThat(updates).hasSize(1);
        UserActivityEventEntity update = updates.get(0);
        assertThat(update.getEntityType()).isEqualTo("run_schedule");
        // в пути проекта нет: его называет идентификатор из тела
        assertThat(details(update).path("project_id").asText()).isEqualTo(project.getId().toString());
        assertThat(update.getStatusCode()).isEqualTo(200);
        // какой адаптер выбран — не показывается: виден только факт сохранения
        assertThat(update.getDetailsJson()).doesNotContain("jenkins@").doesNotContain("Scheduled launch")
                .doesNotContain("\"changes\"").doesNotContain("external_gate_bindings_changed");
        assertThat(update.getEntityTitleSnapshot()).isNull();
    }

    @Test
    void triggerRejectedBeforeLaunchIsJournaledByTheInterceptor() throws Exception {
        UUID scheduleId = createSchedule(flow.getCanonicalName());

        // ключ идемпотентности длиннее предела отклонён до подготовки запуска: службе запуска нечего записать
        mockMvc.perform(post("/api/run-schedules/{scheduleId}/trigger", scheduleId)
                        .header("Authorization", "Bearer " + token).header("Idempotency-Key", "k".repeat(129)))
                .andExpect(status().isBadRequest());

        List<UserActivityEventEntity> rejections = awaitMutations(event -> "run_schedules.trigger".equals(event.getAction())
                && scheduleId.toString().equals(event.getEntityId()));
        assertThat(rejections).hasSize(1);
        assertThat(rejections.get(0).getEntityId()).isEqualTo(scheduleId.toString());
        assertThat(rejections.get(0).getEntityType()).isEqualTo("run_schedule");
        assertThat(rejections.get(0).getResult().name()).isEqualTo("FAILURE");
        assertThat(rejections.get(0).getStatusCode()).isEqualTo(400);
        assertThat(rejections.get(0).getUserId()).isEqualTo("test");
        assertThat(rejections.get(0).getErrorCode()).isEqualTo("validation_error");
        assertThat(rejections.get(0).getErrorMessage()).isNull();
        // тело не прочитано и справочник не читается: отказ называет расписание из пути, без проекта и сценария
        assertThat(rejections.get(0).getProjectId()).isNull();
        assertThat(rejections.get(0).getEntityTitleSnapshot()).isNull();
        // отклонённое значение из заголовка в журнале нет
        assertThat(String.valueOf(rejections.get(0).getDetailsJson())).doesNotContain("kkkk");
    }

    @Test
    void manualTriggerThatCouldNotLaunchIsJournaledAsFailedLaunch() throws Exception {
        UUID scheduleId = createSchedule(flow.getCanonicalName());
        // исполнители недоступны: подготовка запуска на исполнителе завершается повторяемым сбоем
        jdbcTemplate.update("UPDATE run_workers SET last_heartbeat_at = ?", java.sql.Timestamp.from(Instant.now().minus(Duration.ofDays(1))));
        try {
            mockMvc.perform(post("/api/run-schedules/{scheduleId}/trigger", scheduleId)
                            .header("Authorization", "Bearer " + token).header("Idempotency-Key", UUID.randomUUID().toString()))
                    .andExpect(status().isServiceUnavailable());

            // одна строка на запрос: отказ пишет перехватчик — с кодом ответа и причиной, службу он не дублирует
            List<UserActivityEventEntity> rows = awaitMutations(event -> "run_schedules.trigger".equals(event.getAction())
                    && scheduleId.toString().equals(event.getEntityId()));
            assertThat(rows).hasSize(1);
            assertThat(rows.get(0).getResult().name()).isEqualTo("FAILURE");
            assertThat(rows.get(0).getUserId()).isEqualTo("test");
            assertThat(rows.get(0).getStatusCode()).isEqualTo(503);
            // причина названа точно: исполнителя нет, а не «создание не удалось»
            assertThat(rows.get(0).getErrorCode()).isEqualTo("run_worker_unavailable");
        } finally {
            jdbcTemplate.update("UPDATE run_workers SET last_heartbeat_at = ?", java.sql.Timestamp.from(Instant.now()));
            awaitWorkerSettingsApplied("worker_solo");
        }
    }

    private UUID createSchedule(String flowCanonicalName) throws Exception {
        return UUID.fromString(created(post("/api/run-schedules"), token, objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(), "target_branch", "main", "flow_canonical_name", flowCanonicalName,
                "feature_request", "Scheduled launch", "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local", "cron_expr", "0 */30 * * * *", "timezone", "UTC", "overlap_strategy", "skip")),
                null).path("id").asText());
    }

    private static String externalGateFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: External Gate Flow
                status: published
                start_node_id: gate-step
                failure_node_id: complete
                nodes:
                  - id: gate-step
                    title: External Gate
                    type: external_gate
                    execution_context: []
                    adapter:
                      type: jenkins
                    on_success:
                      transition: complete
                    on_rework:
                      transition: complete
                      max_loop_count: 1
                      keep_changes: true
                      session_policy: resume_previous_session
                    on_timeout:
                      transition: complete
                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    // ---------- вспомогательные ----------

    private List<UUID> unfinishedRuns() {
        return jdbcTemplate.queryForList(
                "select id from runs where status not in ('COMPLETED','FAILED','CANCELLED')", UUID.class);
    }

    private void cancelUnfinishedRuns() throws Exception {
        for (UUID runId : unfinishedRuns()) {
            cancel(runId);
        }
    }

    private void finishRun(UUID runId) throws Exception {
        cancel(runId);
        long deadline = System.currentTimeMillis() + RUN_TIMEOUT.toMillis();
        while (System.currentTimeMillis() < deadline && unfinishedRuns().contains(runId)) {
            Thread.sleep(100);
        }
        assertThat(unfinishedRuns()).doesNotContain(runId);
    }

    private void cancel(UUID runId) throws Exception {
        mockMvc.perform(post("/api/runs/{runId}/cancel", runId).header("Authorization", "Bearer " + adminToken)
                .contentType(MediaType.APPLICATION_JSON).content("{\"comment\":\"test cleanup\"}")).andReturn();
    }

    /** Запуск в команде с согласованием на первом узле: до гейта не нужно ни одного шага исполнителя. */
    private GateInstanceEntity reviewGate() throws Exception {
        UUID teamId = createTeam("journal-review-" + UUID.randomUUID()).getId();
        Project own = createProject(initGitRemoteRepoOnce().toUri().toString(), teamId);
        poToken = loginFresh(createTeamUser("po" + UUID.randomUUID(), "test", TeamRole.PRODUCT_OWNER, teamId).getUsername(), "test");
        qaToken = loginFresh(createTeamUser("QA" + UUID.randomUUID(), "test", TeamRole.QA, teamId).getUsername(), "test");
        String flowId = "journal-review-" + UUID.randomUUID();
        FlowVersion review = createPublishedFlow(flowId, """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Review
                status: published
                start_node_id: approval
                nodes:
                  - id: approval
                    title: Approval
                    type: human_approval
                    execution_context: []
                    assignee: PRODUCT_OWNER
                    reviewers: [QA, SA]
                    on_approve: {transition: done}
                    on_rework: {transition: done}
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                """.formatted(flowId, flowId), "approval");
        UUID runId = launch(adminToken, own.getId(), review.getCanonicalName(), "Review me");
        return waitForGateStatus(runId, RUN_TIMEOUT, GateStatus.AWAITING_ASSIGNEE_DECISION);
    }

    private UUID launch(String user, UUID projectId, String flowCanonicalName, String featureRequest) throws Exception {
        return UUID.fromString(created(post("/api/runs"), user, objectMapper.writeValueAsString(Map.of(
                "project_id", projectId, "flow_canonical_name", flowCanonicalName, "feature_request", featureRequest,
                "ai_session_mode", "isolated_attempt_sessions", "publish_mode", "local")),
                UUID.randomUUID().toString()).path("run_id").asText());
    }

    private void startReview(String route) throws Exception {
        assertThat(send(poToken, route + "/start-review", objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", read(poToken, route + "/review").path("gate_version").asLong(),
                "initial_verdict", "APPROVE", "comment", "initial",
                "client_request_id", UUID.randomUUID().toString())), null)).isEqualTo(200);
    }

    private long cycleVersion(String route) throws Exception {
        return read(qaToken, route + "/review").path("cycle").path("version").asLong();
    }

    private JsonNode read(String user, String route) throws Exception {
        MvcResult result = mockMvc.perform(get(route).header("Authorization", "Bearer " + user)).andReturn();
        assertThat(result.getResponse().getStatus())
                .as("response: %s", result.getResponse().getContentAsString(StandardCharsets.UTF_8)).isEqualTo(200);
        return data(result);
    }

    private String publicationFlow(String flowId) {
        return createPublishedFlow(flowId, publicationGateFlowYaml(flowId), "review").getCanonicalName();
    }

    private MvcResult launchExternal(String apiKey, String body, String key) throws Exception {
        return mockMvc.perform(post("/api/external/v1/runs/launch").header("Authorization", "ApiKey " + apiKey)
                        .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn();
    }

    private String apiKeyFor(UUID projectId) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/settings/api-keys").header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(Map.of(
                                "name", "journal-" + UUID.randomUUID(), "expires_at", Instant.now().plus(Duration.ofDays(1)).toString(),
                                "key_type", "SYSTEM",
                                "allowed_project_ids", List.of(projectId.toString())))))
                .andExpect(status().isCreated()).andReturn();
        JsonNode data = data(result);
        return data.path("api_key").asText(data.path("plaintext").asText(null));
    }

    private JsonNode created(MockHttpServletRequestBuilder builder, String user, String body, String key) throws Exception {
        var request = builder.header("Authorization", "Bearer " + user).contentType(MediaType.APPLICATION_JSON).content(body);
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        MvcResult result = mockMvc.perform(request).andReturn();
        assertThat(result.getResponse().getStatus())
                .as("response: %s", result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .isBetween(200, 299);
        return data(result);
    }

    /** POST с телом и, если задан, ключом идемпотентности; возвращает код состояния ответа. */
    private int send(String user, String route, String body, String key) throws Exception {
        var request = post(route).header("Authorization", "Bearer " + user).contentType(MediaType.APPLICATION_JSON).content(body);
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        MvcResult result = mockMvc.perform(request).andReturn();
        assertThat(result.getResponse().getStatus())
                .as("response: %s", result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .isBetween(200, 299);
        return result.getResponse().getStatus();
    }

    private JsonNode data(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).path("data");
    }

    private JsonNode details(UserActivityEventEntity event) throws Exception {
        return objectMapper.readTree(event.getDetailsJson());
    }

    /** Строка повторного обращения: идемпотентный совет пометил запрос повтором команды. */
    private static boolean replayed(UserActivityEventEntity event) {
        try {
            return REPLAYS.readTree(event.getDetailsJson()).path("replay").asBoolean(false);
        } catch (IOException unreadable) {
            return false;
        }
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper REPLAYS = new com.fasterxml.jackson.databind.ObjectMapper();

    /**
     * Дождаться первого подходящего события изменения и записи всего, что пришло в очередь до проверки: зонд
     * встаёт в очередь после событий запроса и виден в таблице лишь после них, поэтому повтор — если он есть — уже проявился.
     */
    private List<UserActivityEventEntity> awaitMutations(Predicate<UserActivityEventEntity> criteria)
            throws InterruptedException {
        UUID barrier = JournalProbe.enqueue(writer);
        List<UserActivityEventEntity> found = List.of();
        long deadline = System.nanoTime() + AWAIT.toNanos();
        while (System.nanoTime() < deadline) {
            // Между двумя SELECT писатель может записать повтор и зонд. Читаем события после зонда.
            if (JournalProbe.written(activityRepository, barrier)) {
                found = mutationsOf(criteria);
                if (!found.isEmpty()) {
                    return found;
                }
            }
            Thread.sleep(25);
        }
        assertThat(found).as("journal events matching the request (probe written: %s); actions seen: %s",
                JournalProbe.written(activityRepository, barrier),
                events(UserActivityType.USER_MUTATION).stream().map(UserActivityEventEntity::getAction).toList()).isNotEmpty();
        return found;
    }

    private List<UserActivityEventEntity> mutationsOf(Predicate<UserActivityEventEntity> criteria) {
        return events(UserActivityType.USER_MUTATION).stream().filter(criteria).toList();
    }

    private List<UserActivityEventEntity> events(UserActivityType type) {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(type.name()), null, null, null, null, null, null, null, null, null), 500);
    }
}
