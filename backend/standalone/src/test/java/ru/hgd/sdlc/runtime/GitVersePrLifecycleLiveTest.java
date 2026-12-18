package ru.hgd.sdlc.runtime;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.application.execution.port.out.RunPrMergeTransitions;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.service.RunPrStateService;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.project.ProjectStatus;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

/**
 * Живой E2E жизненного цикла PR-группы против реального GitVerse (api.gitverse.ru):
 * ран в PR-режиме открывает настоящий PR, закрытие без мёрджа уводит ран из
 * awaiting_merge в publish_failed (PR_CLOSED_WITHOUT_MERGE), retry открывает свежий PR.
 *
 * Выключен по умолчанию и включается только переменной окружения — сетевой тест
 * с побочными эффектами в реальном репозитории не должен попадать в обычный прогон:
 *
 * <pre>
 * GITVERSE_E2E_TOKEN=&lt;token&gt; ./gradlew test --tests "ru.hgd.sdlc.runtime.GitVersePrLifecycleLiveTest"
 * </pre>
 *
 * Необязательные переменные: GITVERSE_E2E_REPO_URL, GITVERSE_E2E_API_BASE_URL,
 * GITVERSE_E2E_USERNAME, GITVERSE_E2E_BRANCH (по умолчанию — тестовый проект hg-sdlc-test-project).
 * Мёрдж через публичный API GitVerse недоступен (нет merge-эндпоинта), поэтому
 * терминальный «merged → completed» живьём не проверяется — он покрыт юнит-тестами
 * RunPrStateService/PublishPipelineTxService и каталожным PublicationPrPollService.
 */
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@Import(RuntimeIntegrationTestConfig.class)
@EnabledIfEnvironmentVariable(named = "GITVERSE_E2E_TOKEN", matches = ".+")
class GitVersePrLifecycleLiveTest extends RuntimeIntegrationTestBase {
    private static final String ACCEPT_HEADER = "application/vnd.gitverse.object+json;version=1";
    private static final String DEFAULT_REPO_URL = "https://gitverse.ru/iigchernenko/hg-sdlc-test-project.git";
    private static final String DEFAULT_API_BASE_URL = "https://api.gitverse.ru";
    private static final String DEFAULT_USERNAME = "iigchernenko";

    @Autowired
    private RunPrStateService runPrStateService;
    @Autowired
    private WorkerRegistrationSession registration;
    @Autowired
    private RunWorkerQueueRepository queue;
    @Autowired
    private RunPrMergeTransitions transitions;

    private String token;
    private Project project;
    private String repoUrl;
    private String apiBaseUrl;
    private String gitUsername;
    private String apiToken;

    @BeforeEach
    void setUpLive() throws Exception {
        resetRuntimeData();
        repoUrl = envOrDefault("GITVERSE_E2E_REPO_URL", DEFAULT_REPO_URL);
        apiBaseUrl = envOrDefault("GITVERSE_E2E_API_BASE_URL", DEFAULT_API_BASE_URL);
        gitUsername = envOrDefault("GITVERSE_E2E_USERNAME", DEFAULT_USERNAME);
        apiToken = System.getenv("GITVERSE_E2E_TOKEN");
        configureRuntime(tempDir.resolve("workspace"), "");
        token = loginAsTestUser();
        project = createGitVerseProject();
    }

    @Test
    void closedPrMovesRunToPublishFailedAndRetryOpensFreshPr() throws Exception {
        String marker = "live-e2e-" + UUID.randomUUID() + ".md";
        var flow = createPublishedFlow("gitverse-live-pr-flow", livePublicationFlowYaml("gitverse-live-pr-flow", marker), "edit");

        UUID runId = createPrRunViaApi(token, project.getId(), flow.getCanonicalName(),
                "live gitverse e2e: awaiting-merge rejection " + UUID.randomUUID());
        wakeOwnedRun(runId);
        RunEntity waiting = waitForRunStatus(runId, Duration.ofSeconds(90), RunStatus.WAITING_GATE);
        Assertions.assertEquals("live gitverse e2e\n", Files.readString(Path.of(waiting.getWorkspaceRoot(), "main", marker)));
        approvePublicationGate(runId, token);

        RunEntity awaiting = waitForRunStatus(runId, Duration.ofSeconds(120),
                RunStatus.AWAITING_MERGE, RunStatus.PUBLISH_FAILED);
        Assertions.assertEquals(RunStatus.AWAITING_MERGE, awaiting.getStatus(),
                awaiting.getErrorCode() + ": " + awaiting.getErrorMessage());
        Integer firstPrNumber = jdbcTemplate.queryForObject(
                "SELECT pr_number FROM run_repositories WHERE run_id = ? AND alias = 'main'", Integer.class, runId);
        String firstPrUrl = jdbcTemplate.queryForObject(
                "SELECT pr_url FROM run_repositories WHERE run_id = ? AND alias = 'main'", String.class, runId);
        Assertions.assertNotNull(firstPrNumber, "run must store the live PR number");
        Assertions.assertTrue(firstPrUrl.contains("/pulls/" + firstPrNumber), "stored pr_url must match the PR number");

        // 3. Живой статус: открытый PR не финализирует ран
        runPrStateService.pollAwaitingMergeRuns(registration, queue, transitions);
        Assertions.assertEquals(RunStatus.AWAITING_MERGE, runRepository.findById(runId).orElseThrow().getStatus());

        // 4. Человек закрывает PR без мёрджа → ран обязан покинуть awaiting_merge
        closePullRequestOnGitVerse(firstPrNumber);
        runPrStateService.pollAwaitingMergeRuns(registration, queue, transitions);
        RunEntity rejected = waitForRunStatus(runId, Duration.ofSeconds(30), RunStatus.PUBLISH_FAILED);
        Assertions.assertEquals("PR_CLOSED_WITHOUT_MERGE", rejected.getErrorCode(), rejected.getErrorMessage());
        Assertions.assertEquals("merge", rejected.getPublishErrorStep());
        Assertions.assertEquals("FAILED", jdbcTemplate.queryForObject(
                "SELECT pr_status FROM run_repositories WHERE run_id = ? AND alias = 'main'", String.class, runId));
        boolean hasRejectionCause = auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId).stream()
                .anyMatch((event) -> "publish_pr_group_rejected".equals(event.getEventType()));
        Assertions.assertTrue(hasRejectionCause, "audit must keep publish_pr_group_rejected cause event");

        // 5. Retry publish: закрытый PR не переиспользуется — в GitVerse открывается свежий
        mockMvc.perform(post("/api/runs/{runId}/publish/retry", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        wakeOwnedRun(runId);
        RunEntity reAwaiting = waitForRunStatus(runId, Duration.ofSeconds(120),
                RunStatus.AWAITING_MERGE, RunStatus.PUBLISH_FAILED);
        Assertions.assertEquals(RunStatus.AWAITING_MERGE, reAwaiting.getStatus(),
                reAwaiting.getErrorCode() + ": " + reAwaiting.getErrorMessage());
        Integer secondPrNumber = jdbcTemplate.queryForObject(
                "SELECT pr_number FROM run_repositories WHERE run_id = ? AND alias = 'main'", Integer.class, runId);
        Assertions.assertNotEquals(firstPrNumber, secondPrNumber, "retry must open a fresh PR, not reuse the closed one");
        Assertions.assertEquals("open", fetchPullRequestStateOnGitVerse(secondPrNumber).path("state").asText());

        // 6. Финальная уборка тестового проекта: закрываем PR (мёрдж недоступен из публичного API)
        closePullRequestOnGitVerse(secondPrNumber);
    }

    /** Проверка живого pr-states REST-эндпоинта (тот же fetch, что кормит UI). */
    @Test
    void prStatesEndpointReportsLiveGitVerseState() throws Exception {
        String marker = "pr-states-probe-" + UUID.randomUUID() + ".md";
        var flow = createPublishedFlow("gitverse-live-pr-states-flow",
                livePublicationFlowYaml("gitverse-live-pr-states-flow", marker), "edit");
        UUID runId = createPrRunViaApi(token, project.getId(), flow.getCanonicalName(),
                "live gitverse e2e: pr-states " + UUID.randomUUID());
        wakeOwnedRun(runId);
        RunEntity waiting = waitForRunStatus(runId, Duration.ofSeconds(90), RunStatus.WAITING_GATE);
        Assertions.assertEquals("live gitverse e2e\n", Files.readString(Path.of(waiting.getWorkspaceRoot(), "main", marker)));
        approvePublicationGate(runId, token);
        waitForRunStatus(runId, Duration.ofSeconds(120), RunStatus.AWAITING_MERGE, RunStatus.PUBLISH_FAILED);

        String body = mockMvc.perform(get("/api/runs/{runId}/pr-states", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode states = objectMapper.readTree(body).path("data");
        Assertions.assertTrue(states.isArray() && states.size() == 1, "one repo row expected: " + body);
        Assertions.assertFalse(states.get(0).path("merged").asBoolean(), "fresh PR must not be merged: " + body);
        Assertions.assertFalse(states.get(0).path("closed").asBoolean(), "fresh PR must be open: " + body);
        Assertions.assertFalse(states.get(0).path("unavailable").asBoolean(), "live gitverse state must be resolvable: " + body);

        int prNumber = states.get(0).path("pr_number").asInt();
        closePullRequestOnGitVerse(prNumber);
    }

    private UUID createPrRunViaApi(String authToken, UUID projectId, String flowCanonicalName, String featureRequest) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", projectId,
                "flow_canonical_name", flowCanonicalName,
                "feature_request", featureRequest,
                "launch_source", "run_console",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "pr"
        ));
        String response = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + authToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(objectMapper.readTree(response).path("data").path("run_id").asText());
    }

    private Project createGitVerseProject() {
        UUID projectId = UUID.randomUUID();
        UUID providerId = scmProviderConfigService.create(
                "GitVerse Live " + UUID.randomUUID(),
                "gitea",
                apiBaseUrl,
                gitUsername,
                apiToken
        ).id();
        java.time.Instant now = java.time.Instant.now();
        Project project = Project.builder()
                .id(projectId)
                .name("GitVerse Live E2E")
                .teamId(ru.hgd.sdlc.domain.project.Project.DEFAULT_TEAM_ID)
                .scmProviderId(providerId)
                .status(ProjectStatus.ACTIVE)
                .createdAt(now)
                .updatedAt(now)
                .build();
        Project saved = projectRepository.save(project);
        jdbcTemplate.update(
                """
                INSERT INTO project_repositories (
                    id, project_id, alias, repo_url, default_branch, created_at, updated_at, resource_version
                )
                VALUES (?, ?, 'main', ?, 'master', ?, ?, 0)
                """,
                UUID.randomUUID(),
                saved.getId(),
                repoUrl,
                saved.getCreatedAt(),
                saved.getUpdatedAt()
        );
        return saved;
    }

    private String livePublicationFlowYaml(String flowId, String marker) {
        return publicationGateFlowYaml(flowId).replace("start_node_id: review", "start_node_id: edit")
                .replace("nodes:\n", """
                        nodes:
                          - id: edit
                            title: Create reviewed file
                            type: command
                            execution_context: []
                            instruction: echo 'live gitverse e2e' > %s
                            produced_artifacts: []
                            expected_mutations: []
                            on_success:
                              transition: review
                        """.formatted(marker));
    }

    private void closePullRequestOnGitVerse(int prNumber) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(apiBaseUrl + "/repos/" + ownerAndRepo() + "/pulls/" + prNumber))
                .timeout(Duration.ofSeconds(30))
                .header("Accept", ACCEPT_HEADER)
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiToken)
                .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"state\":\"closed\"}"))
                .build();
        HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        Assertions.assertTrue(response.statusCode() >= 200 && response.statusCode() < 300,
                "close PR " + prNumber + " failed: HTTP " + response.statusCode() + " " + response.body());
    }

    private JsonNode fetchPullRequestStateOnGitVerse(int prNumber) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(apiBaseUrl + "/repos/" + ownerAndRepo() + "/pulls/" + prNumber))
                .timeout(Duration.ofSeconds(30))
                .header("Accept", ACCEPT_HEADER)
                .header("Authorization", "Bearer " + apiToken)
                .GET()
                .build();
        HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        Assertions.assertEquals(200, response.statusCode(), "fetch PR " + prNumber + ": " + response.body());
        return objectMapper.readTree(response.body());
    }

    /** owner/repo из https://gitverse.ru/owner/repo.git */
    private String ownerAndRepo() {
        String path = URI.create(repoUrl).getPath();
        String[] segments = path.replaceAll("\\.git$", "").split("/");
        Assertions.assertTrue(segments.length >= 3, "repo url must be owner/repo: " + repoUrl);
        return segments[segments.length - 2] + "/" + segments[segments.length - 1];
    }

    private String envOrDefault(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
