package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.application.auth.port.in.ApiKeyCommandUseCase;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.ApiKeyActor;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
class ExternalClarificationTest extends RuntimeIntegrationTestBase {
    @Autowired ApiKeyCommandUseCase keys;
    @Autowired ExecutionNodeExecutionRepository executions;
    @MockBean RunWakeUseCase wakeups;

    private GateInstanceEntity gate;
    private User developer;
    private String key;
    private String other;
    private String observer;
    private String system;
    private final String operation = UUID.randomUUID().toString();

    @BeforeEach
    void openQuestion() throws Exception {
        resetRuntimeData();
        configureRuntime(tempDir, null);
        var team = createTeam("form-" + UUID.randomUUID()).getId();
        var project = createProject("https://example.invalid/a.git", team).getId();
        developer = createTeamUser("dev-" + UUID.randomUUID(), "test", TeamRole.DEV, team);
        key = issue(developer, project);
        other = issue(developer, project);
        observer = issue(createTeamUser("qa-" + UUID.randomUUID(), "test", TeamRole.QA, team), project);
        system = keys.createApiKey("S", Instant.now().plusSeconds(600), Set.of(project.toString()), "issuer",
                ApiKeyActor.system()).plaintext();
        var flow = """
                {"nodes":[{"id":"question","type":"ai","clarification":{"enabled":true,"assignee":"DEV"}}]}
                """;
        var form = """
                {"original_form":{"kind":"human-form","version":"1","title":"Retry?",
                 "fields":[{"id":"retry","type":"text","required":true,"label":"Retry","value":null}]}}
                """;
        var run = persistOwnedRunFixture(RunEntity.builder().id(UUID.randomUUID()).projectId(project)
                .targetBranch("main").flowCanonicalName("gate@1.0").flowSnapshotJson(flow)
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS).checkpointMode("PER_ATTEMPT").launchParamsJson("{}")
                .status(RunStatus.WAITING_GATE).currentNodeId("question").featureRequest("read")
                .workspaceRoot(tempDir.toString()).createdBy("test").createdAt(Instant.now()).build());
        var execution = executions.save(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeId("question").nodeKind("ai").attemptNo(1).agentSessionId("session")
                .status(NodeExecutionStatus.WAITING_GATE).currentLine(true).startedAt(Instant.now()).build());
        gate = gateInstanceRepository.save(GateInstanceEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeExecutionId(execution.getId()).nodeId("question").gateKind(GateKind.AI_CLARIFICATION)
                .clarificationTurn(2).assigneeRole("DEV").status(GateStatus.AWAITING_INPUT)
                .payloadJson(form).openedAt(Instant.now()).build());
    }

    private String issue(User actor, UUID project) {
        return keys.createApiKey("K", Instant.now().plusSeconds(600), Set.of(project.toString()), "issuer",
                new ApiKeyActor(ApiKeyActor.Type.USER, actor.getId())).plaintext();
    }

    private JsonNode submit(String credential, Object body, int expected) throws Exception {
        var response = mockMvc.perform(post("/api/external/v1/gates/{id}/answer-clarification", gate.getId())
                        .header("Authorization", "ApiKey " + credential).header("Idempotency-Key", operation)
                        .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsBytes(body)))
                .andExpect(status().is(expected)).andReturn().getResponse();
        return objectMapper.readTree(response.getContentAsByteArray()).path("data");
    }

    private Map<String, Object> answer(String text) {
        return Map.of("expected_gate_version", gate.getResourceVersion(), "answers", Map.of("retry", text));
    }

    @Test
    void acceptsOnceAndRechecksLiveRoleBeforeReplay() throws Exception {
        var body = answer("yes");
        var first = submit(key, body, 200);
        assertThat(first.path("gate_id").textValue()).isEqualTo(gate.getId().toString());
        assertThat(first.path("decision_id").isTextual()).isTrue();
        assertThat(first.path("run_status").textValue()).isEqualToIgnoringCase("QUEUED");
        assertThat(submit(key, body, 200)).isEqualTo(first);
        submit(key, answer("different"), 409);
        submit(other, body, 409);
        var row = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        var payload = objectMapper.readTree(row.getPayloadJson());
        assertThat(payload.path("decision_id")).isEqualTo(first.path("decision_id"));
        assertThat(payload.path("answered_by_id").asText()).isEqualTo(developer.getId().toString());
        assertThat(payload.at("/filled_form/fields/0/value").asText()).isEqualTo("yes");
        developer.setTeamRole(TeamRole.QA);
        developer.setRole(Role.QA);
        developer.setRoles(Set.of(Role.QA));
        userRepository.save(developer);
        submit(key, body, 403);
    }

    @Test
    void rejectsForgedRequestIdAndInvalidAnswerWithoutClosingForm() throws Exception {
        submit(system, answer("yes"), 403);
        submit(observer, answer("yes"), 403);
        submit(key, Map.of("expected_gate_version", gate.getResourceVersion(), "answers", Map.of(),
                "request_id", UUID.randomUUID()), 400);
        submit(key, Map.of("expected_gate_version", gate.getResourceVersion(), "answers", Map.of()), 400);
        submit(key, Map.of("expected_gate_version", 0.1, "answers", Map.of("retry", "yes")), 400);
        submit(key, Map.of("expected_gate_version", gate.getResourceVersion(), "answers", Map.of("retry", "yes"),
                "actor", "admin"), 400);
        submit(key, Map.of("expected_gate_version", gate.getResourceVersion(), "answers", Map.of("retry", false)), 400);
        submit(key, Map.of("expected_gate_version", gate.getResourceVersion() + 1, "answers", Map.of("retry", "yes")), 409);
        assertThat(gateInstanceRepository.findById(gate.getId()).orElseThrow().getStatus())
                .isEqualTo(GateStatus.AWAITING_INPUT);
    }
}
