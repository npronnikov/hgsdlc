package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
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

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
class ExternalGateInputTest extends RuntimeIntegrationTestBase {
    @Autowired ApiKeyCommandUseCase keys;
    @Autowired RunStepService steps;
    @Autowired WorkerRegistrationSession worker;
    @Autowired RunWorkerQueueRepository queue;
    @Autowired OwnedGateInputRepository pending;
    @MockBean RunWakeUseCase wakeups;

    private GateInstanceEntity gate;
    private UUID runId;
    private String key;
    private String secondKey;
    private String system;
    private UUID actorId;
    private final String operation = UUID.randomUUID().toString();

    @BeforeEach
    void openInput() throws Exception {
        resetRuntimeData();
        var repository = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), repository);
        var token = loginAsTestUser();
        var project = createProject(repository);
        var actor = userRepository.findByUsername("test").orElseThrow();
        actorId = actor.getId();
        var projectIds = Set.of(project.getId().toString());
        var expires = Instant.now().plusSeconds(600);
        var asUser = new ApiKeyActor(ApiKeyActor.Type.USER, actor.getId());
        key = keys.createApiKey("K", expires, projectIds, "issuer", asUser).plaintext();
        secondKey = keys.createApiKey("K2", expires, projectIds, "issuer", asUser).plaintext();
        system = keys.createApiKey("S", expires, projectIds, "issuer", ApiKeyActor.system()).plaintext();
        var flow = createPublishedFlow("external-input", FLOW, "draft-questions");
        runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Collect details");
        wakeOwnedRun(runId);
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        for (long i = gate.getResourceVersion(); i < 3; i++) {
            gate.setPayloadJson(gate.getPayloadJson() + " ");
            gate = gateInstanceRepository.save(gate);
        }
    }

    private Map<String, Object> input(String content) {
        return Map.of("expected_gate_version", gate.getResourceVersion(), "artifacts", List.of(
                Map.of("artifact_key", "questions", "path", "questions.md", "scope", "run",
                        "content_base64", encodeBase64(content))), "comment", "answered");
    }

    private JsonNode submit(String credential, String id, Object body, int expected) throws Exception {
        var result = mockMvc.perform(post("/api/external/v1/gates/{gateId}/submit-input", gate.getId())
                        .header("Authorization", "ApiKey " + credential).header("Idempotency-Key", id)
                        .contentType("application/json").content(objectMapper.writeValueAsBytes(body)))
                .andExpect(status().is(expected)).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsByteArray()).path("data");
    }

    private JsonNode current(String route) throws Exception {
        var result = mockMvc.perform(get("/api/external/v1/" + route)
                        .header("Authorization", "ApiKey " + key))
                .andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsByteArray()).path("data");
    }

    private JsonNode history() throws Exception {
        var stored = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        return objectMapper.readTree(stored.getPayloadJson()).path("worker_commands");
    }

    private void applyPending() {
        var queued = queue.findOwnedRun(worker.identity(), runId).orElseThrow();
        steps.processOwnedTickStep(queued.fence());
        assertThat(pending.pendingGateId(runId)).isEmpty();
    }

    @Test
    void acceptsOnceAndExposesTheTransitionOnlyAfterTheWorkerActs() throws Exception {
        var body = input("Ответ: ёж");
        var selected = current("gates/" + gate.getId());
        assertThat(selected.path("gate_version").longValue()).isEqualTo(3L);
        assertThat(selected.at("/input/permissions/can_submit").asBoolean()).isTrue();
        var result = submit(key, operation, body, 202);
        assertThat(result.size()).isEqualTo(3);
        assertThat(result.path("run_id").asText()).isEqualTo(runId.toString());
        assertThat(result.path("gate_id").asText()).isEqualTo(gate.getId().toString());
        assertThat(result.path("accepted").booleanValue()).isTrue();
        assertThat(submit(key, operation, body, 202)).isEqualTo(result);
        submit(key, operation, input("edited"), 409);
        submit(key, UUID.randomUUID().toString(), body, 409);
        submit(secondKey, operation, body, 409);
        assertThat(history().size()).isEqualTo(1);
        assertThat(history().get(0).toString()).contains(actorId.toString()).doesNotContain("issuer", "Ответ", "content_base64");
        assertThat(pending.pendingGateId(runId)).contains(gate.getId());
        assertThat(current("runs/" + runId).path("status").asText()).isEqualTo("QUEUED");
        assertThat(current("gates/" + gate.getId()).path("allowed_actions").toString()).doesNotContain("submit_input");
        applyPending();
        assertThat(history().at("/0/status").textValue()).isEqualTo("APPLIED");
        assertThat(current("gates/" + gate.getId()).path("state").asText()).isEqualTo("SUBMITTED");
        assertThat(current("runs/" + runId).path("current_node_id").asText()).isEqualTo("complete");
        assertThat(submit(key, operation, body, 202)).isEqualTo(result);
        assertThat(history().size()).isEqualTo(1);
    }

    @Test
    void unchangedRequiredFileCanStillFailAtTheWorkerAfterAcceptance() throws Exception {
        var snapshot = objectMapper.readTree(gate.getPayloadJson()).at("/human_input_artifacts/0");
        var workspace = runRepository.findById(runId).orElseThrow().getWorkspaceRoot();
        var path = java.nio.file.Path.of(workspace).resolve(snapshot.path("workspace_path").asText());
        var body = input(java.nio.file.Files.readString(path));
        submit(key, operation, body, 202);
        applyPending();
        assertThat(history().at("/0/status").textValue()).isEqualTo("INVALID");
        assertThat(current("gates/" + gate.getId()).path("state").textValue()).isEqualTo("FAILED_VALIDATION");
        assertThat(current("runs/" + runId).path("status").textValue()).isEqualTo("WAITING_GATE");
        assertThat(submit(key, operation, body, 202).path("accepted").asBoolean()).isTrue();
        assertThat(history().size()).isEqualTo(1);
    }

    @Test
    void invalidInputsAndSystemAreRejectedBeforeAdmission() throws Exception {
        var body = input("answer");
        submit(system, operation, body, 403);
        submit(key, "bad", body, 400);
        for (String invalid : List.of("path", "artifact_key", "scope", "content_base64")) {
            var changed = objectMapper.valueToTree(body);
            ((com.fasterxml.jackson.databind.node.ObjectNode) changed.at("/artifacts/0"))
                    .put(invalid, invalid.equals("path") ? "../outside" : "!");
            submit(key, operation, changed, 400);
        }
        var injected = objectMapper.valueToTree(body);
        ((com.fasterxml.jackson.databind.node.ObjectNode) injected.at("/artifacts/0")).put("text", "hidden");
        submit(key, operation, injected, 400);
        var duplicate = objectMapper.valueToTree(body);
        var artifacts = (com.fasterxml.jackson.databind.node.ArrayNode) duplicate.path("artifacts");
        artifacts.add(artifacts.get(0));
        submit(key, operation, duplicate, 400);
        assertThat(pending.pendingGateId(runId)).isEmpty();
        assertThat(history().size()).isZero();
        submit(key, operation, body, 202);
    }

    private static final String FLOW = """
                id: external-input
                version: "1.0"
                canonical_name: external-input@1.0
                title: Human Input Flow
                description: Runtime human input flow
                status: published
                start_node_id: draft-questions
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: draft-questions
                    title: Draft Questions
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      echo "draft"
                    produced_artifacts:
                      - scope: run
                        path: questions.md
                        required: true
                    expected_mutations: []
                    on_success:
                      transition: answer-questions
                    on_failure:
                      transition: complete

                  - id: answer-questions
                    title: Human answers
                    type: human_input
                    execution_context:
                      - type: artifact_ref
                        node_id: draft-questions
                        path: questions.md
                        scope: run
                        required: true
                        modifiable: true
                        transfer_mode: by_ref
                    instruction: |
                      Fill questions and submit.
                    produced_artifacts:
                      - scope: run
                        path: questions.md
                        required: true
                    expected_mutations: []
                    on_submit:
                      transition: complete
                    on_rework:
                      transition: draft-questions
                    allowed_roles:
                      - FLOW_CONFIGURATOR

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """;
}
