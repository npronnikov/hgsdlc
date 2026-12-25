package ru.hgd.sdlc.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository.UserActivityEventFilter;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Решение по гейту и его повтор с тем же ключом: настоящие HTTP, политики ролей и хранилище квитанций. */
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class GateDecisionReplayJournalTest extends RuntimeIntegrationTestBase {
    @Autowired ExecutionNodeExecutionRepository executions;
    @Autowired UserActivityRepository activityRepository;
    @SpyBean RunWakeUseCase wakeup;
    GateInstanceEntity gate;
    String poToken;
    String qaToken;
    static final String MARKER = "{\"human_approval_contract\":\"role_review_v1\"}";
    static final String FLOW = """
            {"nodes":[{"id":"approval","node_kind":"human_approval","assignee":"PRODUCT_OWNER",
            "reviewers":["QA","SA"],"on_approve":{"transition":"done"},"on_rework":{"transition":"work"}},
            {"id":"done","node_kind":"command"},{"id":"work","node_kind":"command"}]}
            """;

    @BeforeEach void setup() throws Exception {
        // отправку шага исполнителю считаем на её границе: сам исполнитель в тесте не нужен
        reset(wakeup);
        doNothing().when(wakeup).wakeAfterCommit(any());
        resetRuntimeData();
        jdbcTemplate.update("DELETE FROM audit.user_activity_events");
        configureRuntime(tempDir, null);
        UUID teamId = createTeam("http-replay").getId();
        var project = createProject("file:///unused", teamId);
        User po = createTeamUser("po" + UUID.randomUUID(), "test", TeamRole.PRODUCT_OWNER, teamId);
        poToken = login(po.getUsername(), "test");
        qaToken = token(TeamRole.QA, teamId);
        RunEntity run = persistOwnedRunFixture(RunEntity.builder().id(UUID.randomUUID()).projectId(project.getId())
                .targetBranch("main").flowCanonicalName("review@1.0").flowSnapshotJson(FLOW)
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS).launchParamsJson(MARKER)
                .status(RunStatus.WAITING_GATE).currentNodeId("approval").featureRequest("review")
                .workspaceRoot(tempDir.toString()).createdBy("test").createdAt(Instant.now()).build());
        var execution = executions.save(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeId("approval").nodeKind("human_approval").attemptNo(1)
                .status(NodeExecutionStatus.WAITING_GATE).startedAt(Instant.now()).build());
        gate = gateInstanceRepository.save(GateInstanceEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeExecutionId(execution.getId()).nodeId("approval").gateKind(GateKind.HUMAN_APPROVAL)
                .assigneeRole("PRODUCT_OWNER").status(GateStatus.AWAITING_ASSIGNEE_DECISION)
                .payloadJson("{\"human_approval_contract\":\"role_review_v1\",\"reviewers\":[\"QA\",\"SA\"]}")
                .openedAt(Instant.now()).build());
    }

    @Test void reviewDecisionRepeatedWithTheSameKeyIsJournaledTwice() throws Exception {
        assertThat(write(poToken, "start-review", startBody(UUID.randomUUID())).getResponse().getStatus()).isEqualTo(200);
        var body = decisionBody(0, "QA", "REWORK", UUID.randomUUID());

        MvcResult first = write(qaToken, "review-decision", body);
        assertThat(first.getResponse().getStatus()).isEqualTo(200);
        // клиент повторил запрос с тем же ключом и телом: ответ сохранённый, нового решения нет
        assertThat(data(write(qaToken, "review-decision", body))).isEqualTo(data(first));

        // ключ лежит в теле, и идемпотентный совет запрос не помечает: повтор остаётся второй строкой успеха
        awaitDecisions(2);
        Thread.sleep(500);
        List<UserActivityEventEntity> decisions = decisions();
        assertThat(decisions).hasSize(2).allSatisfy(event -> {
            assertThat(event.getAction()).isEqualTo("runtime.gates.review_decision");
            assertThat(event.getResult().name()).isEqualTo("SUCCESS");
            assertThat(event.getEntityId()).isEqualTo(gate.getId().toString());
        });
        assertThat(objectMapper.readTree(decisions.get(0).getDetailsJson()).path("decision").asText()).isEqualTo("REWORK");
    }

    @Test void keyReusedWithADifferentDecisionIsJournaledAsAFailure() throws Exception {
        assertThat(write(poToken, "start-review", startBody(UUID.randomUUID())).getResponse().getStatus()).isEqualTo(200);
        UUID key = UUID.randomUUID();
        assertThat(write(qaToken, "review-decision", decisionBody(0, "QA", "REWORK", key)).getResponse().getStatus())
                .isEqualTo(200);
        // тот же ключ, другое решение — не повтор, а отклонённая попытка
        assertThat(write(qaToken, "review-decision", decisionBody(0, "QA", "APPROVE", key)).getResponse().getStatus())
                .isEqualTo(409);

        awaitDecisions(2);
        Thread.sleep(500);
        assertThat(decisions().stream().map(event -> event.getResult().name()).sorted().toList())
                .containsExactly("FAILURE", "SUCCESS");
    }

    private List<UserActivityEventEntity> decisions() {
        return activityRepository.findEvents(new UserActivityEventFilter(
                null, List.of(UserActivityType.USER_MUTATION.name()), null, null, null, null, null, null, null, null, null),
                500).stream().filter(event -> "runtime.gates.review_decision".equals(event.getAction())).toList();
    }

    private void awaitDecisions(int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < deadline && decisions().size() < expected) {
            Thread.sleep(50);
        }
        assertThat(decisions()).hasSize(expected);
    }

    Map<String, Object> startBody(UUID key) {
        var body = new LinkedHashMap<String, Object>();
        body.put("expected_gate_version", gate.getResourceVersion());
        body.put("initial_verdict", "APPROVE");
        body.put("comment", "initial");
        body.put("rework", null);
        body.put("client_request_id", key.toString());
        return body;
    }

    Map<String, Object> decisionBody(long version, String role, String verdict, UUID key) {
        return new LinkedHashMap<>(Map.of("expected_cycle_version", version, "reviewer_role", role,
                "verdict", verdict, "comment", "decision", "client_request_id", key.toString()));
    }

    String token(TeamRole role, UUID team) throws Exception {
        var actor = createTeamUser(role.name() + UUID.randomUUID(), "test", role, team);
        return login(actor.getUsername(), "test");
    }

    MvcResult write(String token, String path, Map<String, Object> body) throws Exception {
        return mockMvc.perform(post("/api/runtime/gates/{id}/" + path, gate.getId())
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(objectMapper.writeValueAsString(body))).andReturn();
    }

    JsonNode data(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsByteArray()).path("data");
    }
}
