package ru.hgd.sdlc.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.execution.RunStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentModelCatalogPort;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = {HgdSdlcApplication.class, ExternalRuntimeControllerTest.AgentStubs.class})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class ExternalIdempotencyTest extends RuntimeIntegrationTestBase {
    @Value("${hgsdlc.worker.workspace-root}")
    private Path workerWorkspace;

    @Autowired
    private CodingAgentModelCatalogPort modelCatalog;

    @Autowired private ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase keys;
    @Autowired private ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase cancellation;

    @Test
    void scopedLaunchReplaysOnlyWithinALiveKey() throws Exception {
        String repoUrl = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(workerWorkspace, repoUrl);
        awaitWorkerSettingsApplied("worker_solo");
        await().atMost(Duration.ofSeconds(10)).ignoreException(RunModelException.class).untilAsserted(() ->
                assertThat(modelCatalog.loadModels("codex")).extracting(AcpModelInfo::modelId).contains("test-model"));
        loginFresh("admin", "admin");
        var project = createProject(repoUrl);
        var other = createProject(repoUrl);
        var flow = createPublishedFlow("receipt-flow", ExternalRuntimeControllerTest.aiEnvFlowYaml("receipt-flow"), "ai-step");
        var body = objectMapper.writeValueAsString(Map.of("project_id", project.getId(),
                "flow_canonical_name", flow.getCanonicalName(), "feature_request", "Fixture request",
                "publish_mode", "local", "env", Map.of("ticket", "ABC-1", "team", "core")));
        var user = new ApiKeyActor(ApiKeyActor.Type.USER, userRepository.findByUsername("admin").orElseThrow().getId());
        var operation = UUID.randomUUID().toString();
        var ids = new java.util.HashSet<String>();
        for (var type : List.of(user, ApiKeyActor.system())) {
            var key = keys.createApiKey("integration", Instant.now().plusSeconds(600),
                    java.util.Set.of(project.getId().toString()), "issuer", type);
            String secret = key.plaintext();
            launch(secret, body, "invalid", 400);
            var barrier = new java.util.concurrent.CyclicBarrier(2);
            java.util.concurrent.Callable<JsonNode> delivery = () -> {
                barrier.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return launch(secret, body, operation, 201);
            };
            JsonNode first;
            try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
                var one = pool.submit(delivery);
                var two = pool.submit(delivery);
                first = one.get();
                assertThat(two.get()).isEqualTo(first);
            }
            assertThat(first).isEqualTo(launch(secret, body, operation, 201));
            assertThat(ids.add(first.path("run_id").asText())).isTrue();
            launch(secret, body.replace("Fixture request", "Changed request"), operation, 409);
            var runId = UUID.fromString(first.path("run_id").asText());
            cancellation.cancelRun(runId, null);
            // STOPPING still blocks the next launch on this branch until the worker finishes.
            waitForRunStatus(runId, Duration.ofSeconds(30), RunStatus.CANCELLED, RunStatus.COMPLETED, RunStatus.FAILED);
            keys.updateApiKeyProjects(key.key().getId(), java.util.Set.of(other.getId().toString()));
            launch(secret, body, operation, 403);
            keys.revokeApiKey(key.key().getId());
            launch(secret, body, operation, 401);
        }
        assertThat(ids).hasSize(2);
    }

    private JsonNode launch(String secret, String body, String operation, int statusCode) throws Exception {
        var request = post("/api/external/v1/runs/launch")
                .header("Authorization", "ApiKey " + secret).header("Idempotency-Key", operation)
                .contentType(MediaType.APPLICATION_JSON).content(body);
        var result = mockMvc.perform(request).andExpect(status().is(statusCode)).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsByteArray()).path("data");
    }
}
