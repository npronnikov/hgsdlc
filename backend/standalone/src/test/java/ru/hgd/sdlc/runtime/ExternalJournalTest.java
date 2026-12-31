package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.ArrayList;
import java.util.Base64;
import static org.awaitility.Awaitility.await;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "user-audit.events.user-view.enabled=true", classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc(print = org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint.NONE)
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
class ExternalJournalTest extends RuntimeIntegrationTestBase {
    @Autowired ApiKeyCommandUseCase keys;
    @Autowired JdbcTemplate db;
    @MockBean RunWakeUseCase wakeups;

    private final String marker = "audit-marker-" + UUID.randomUUID();

    @Test
    void auditorSeesActorAndCredentialButNoCommandOrResponseContent() throws Exception {
        resetRuntimeData();
        var repository = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), repository);
        loginAsTestUser();
        loginAsAdmin();
        var auditor = loginFresh("auditor", "auditor");
        var project = createProject(repository);
        var actor = userRepository.findByUsername("test").orElseThrow();
        var projects = Set.of(project.getId().toString());
        var expires = Instant.now().plusSeconds(600);
        var credential = keys.createApiKey("test-actor", expires, projects, "admin",
                new ApiKeyActor(ApiKeyActor.Type.USER, actor.getId()));
        var other = createProject("https://example.invalid/automation.git");
        var system = keys.createApiKey("test-ci", expires, Set.of(other.getId().toString()), "admin", ApiKeyActor.system());
        var flow = createPublishedFlow("external-input", ExternalGateInputTest.FLOW
                .replace("questions.md", "questions-" + marker + ".md")
                .replace("echo \"draft\"", "echo " + marker + "-log"), "draft-questions");
        var body = Map.of("project_id", project.getId(), "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", marker + "-request", "env", Map.of("ticket", marker + "-env"));
        var run = launch(credential.plaintext(), body);
        var automated = launch(system.plaintext(), Map.of("project_id", other.getId(),
                "flow_canonical_name", flow.getCanonicalName(), "feature_request", marker + "-ci"));
        verifyRun(automated, system.key().getId(), "system", system.key().getId(), "SYSTEM");
        verifyRun(run, credential.key().getId(), actor.getUsername(), actor.getId(), "HUMAN");
        wakeOwnedRun(run);
        waitForRunStatus(run, Duration.ofSeconds(15), RunStatus.WAITING_GATE);
        var gate = waitForGateStatus(run, Duration.ofSeconds(15), GateStatus.AWAITING_INPUT);
        String auth = "ApiKey " + credential.plaintext();
        var card = mockMvc.perform(get("/api/external/v1/gates/{id}", gate.getId()).header("Authorization", auth))
                .andExpect(status().isOk()).andReturn().getResponse();
        var data = objectMapper.readTree(card.getContentAsByteArray()).path("data");
        var file = data.at("/artifacts/0");
        var version = file.path("artifact_version_id").asText();
        assertThat(version).isNotBlank();
        var log = mockMvc.perform(get("/api/external/v1/runs/{id}/nodes/{nodeId}/log", run, file.path("node_execution_id").asText())
                        .header("Authorization", auth).param("source", "stdout"))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(objectMapper.readTree(log.getContentAsByteArray()).at("/data/content").asText()).contains(marker + "-log");
        var response = mockMvc.perform(get("/api/external/v1/gates/{id}/artifacts/{version}/download", gate.getId(), version)
                        .param("expected_gate_version", data.path("gate_version").asText()).header("Authorization", auth))
                .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(response.getContentAsByteArray()).isNotEmpty();

        var deny = post("/api/external/v1/gates/{id}/approve", gate.getId())
                .header("Authorization", "ApiKey " + system.plaintext()).header("Idempotency-Key", UUID.randomUUID())
                .contentType("application/json").content(objectMapper.writeValueAsBytes(Map.of("expected_gate_version", 0,
                        "comment", marker + "-decision", "reviewed_artifact_version_ids", List.of())));
        mockMvc.perform(deny).andExpect(status().isForbidden());

        var content = Base64.getEncoder().encodeToString((marker + "-content").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var contract = data.at("/input/contracts/0");
        var input = Map.of("expected_gate_version", gate.getResourceVersion(), "comment", marker + "-comment",
                "artifacts", List.of(Map.of("artifact_key", contract.path("artifact_key").asText(),
                        "scope", contract.path("scope").asText(), "path", contract.path("path").asText(),
                        "content_base64", content)));
        mockMvc.perform(post("/api/external/v1/gates/{id}/submit-input", gate.getId())
                        .header("Authorization", auth).header("Idempotency-Key", UUID.randomUUID())
                        .contentType("application/json").content(objectMapper.writeValueAsBytes(input)))
                .andExpect(status().isAccepted());

        await().atMost(Duration.ofSeconds(12)).untilAsserted(() -> {
            var events = recent(auditor);
            var user = facts(events, "runs.launch.create", credential.key().getId(), 201);
            assertThat(user.path("user_id").asText()).isEqualTo(actor.getUsername());
            assertThat(user.at("/details/actor_user_id").textValue()).isEqualTo(actor.getId().toString());
            assertThat(user.path("on_behalf_of").textValue()).isEqualTo("api_key:test-actor");
            for (var action : List.of("runs.nodes.log", "gates.artifacts.download", "gates.submit_input")) {
                var event = facts(events, action, credential.key().getId(), action.endsWith("submit_input") ? 202 : 200);
                assertThat(event.path("user_id").textValue()).isEqualTo(actor.getUsername());
                if (action.endsWith("download")) {
                    assertThat(event.at("/details/artifact_version_id").textValue()).isEqualTo(version);
                }
            }
            var ci = facts(events, "runs.launch.create", system.key().getId(), 201);
            assertThat(ci.path("user_id").textValue()).isEqualTo("system");
            assertThat(ci.at("/details/actor_user_id").isMissingNode()).isTrue();
            assertThat(ci.path("on_behalf_of").textValue()).isEqualTo("api_key:test-ci");
            facts(events, "api_key.authenticated", credential.key().getId(), 201);
            facts(events, "api_key.authenticated", system.key().getId(), 201);
            assertThat(events).anySatisfy(entry -> {
                assertThat(entry.path("event_type").textValue()).isEqualTo("ACCESS_DENIED");
                assertThat(entry.path("user_id").textValue()).isEqualTo("system");
                assertThat(entry.path("status_code").intValue()).isEqualTo(403);
                assertThat(entry.at("/details/key_id").textValue()).isEqualTo(system.key().getId().toString());
            });
            assertThat(events.toString()).doesNotContain(marker, content, credential.plaintext(), system.plaintext(),
                    tempDir.toString(), "ApiKey ", "content_base64");
        });
        var masked = recent(loginAsAdmin());
        assertThat(masked).anySatisfy(item -> {
            assertThat(item.path("action").asText()).isEqualTo("runs.launch.create");
            assertThat(item.has("user_id") || item.has("details") || item.has("on_behalf_of")).isFalse();
        });
    }

    private UUID launch(String credential, Object request) throws Exception {
        var response = mockMvc.perform(post("/api/external/v1/runs/launch")
                        .header("Authorization", "ApiKey " + credential).header("Idempotency-Key", UUID.randomUUID())
                        .contentType("application/json").content(objectMapper.writeValueAsBytes(request)))
                .andExpect(status().isCreated()).andReturn().getResponse();
        return UUID.fromString(objectMapper.readTree(response.getContentAsByteArray()).at("/data/run_id").asText());
    }

    private void verifyRun(UUID run, UUID key, String login, UUID actor, String type) {
        assertThat(runRepository.findById(run).orElseThrow().getCreatedBy()).isEqualTo(login);
        assertThat(db.queryForObject("SELECT api_key_id FROM runs WHERE id = ?", UUID.class, run)).isEqualTo(key);
        var created = db.queryForMap("SELECT actor_id, actor_type FROM audit_events WHERE run_id = ? AND event_type = 'run_created'", run);
        assertThat(created.get("actor_id").toString()).isEqualTo(actor.toString());
        assertThat(created.get("actor_type").toString()).isEqualTo(type);
    }

    private List<JsonNode> recent(String token) throws Exception {
        var response = mockMvc.perform(get("/api/user-activity").header("Authorization", "Bearer " + token)
                        .param("types", "API_KEY_USED,USER_MUTATION,USER_VIEW,ACCESS_DENIED")
                        .param("limit", "100")).andExpect(status().isOk()).andReturn().getResponse();
        var items = new ArrayList<JsonNode>();
        objectMapper.readTree(response.getContentAsByteArray()).at("/data/items").forEach(items::add);
        return items;
    }

    private JsonNode facts(List<JsonNode> events, String action, UUID key, int statusCode) {
        var matching = events.stream().filter(event -> action.equals(event.path("action").asText())
                && key.toString().equals(event.at("/details/key_id").asText())
                && event.path("status_code").asInt() == statusCode).toList();
        assertThat(matching).as("Audit entry for %s with status %s", action, statusCode).isNotEmpty();
        var row = matching.getFirst();
        assertThat(row.path("status_code").intValue()).isEqualTo(statusCode);
        assertThat(row.at("/details/issued_by").textValue()).isEqualTo("admin");
        assertThat(row.path("auth_method").asText()).isEqualTo("api_key");
        assertThat(row.at("/details/key_type").textValue()).isEqualTo(
                row.path("user_id").asText().equals("system") ? "SYSTEM" : "USER");
        return row;
    }
}
