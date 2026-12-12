package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.application.execution.command.*;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.execution.result.GateReviewStateResult;
import ru.hgd.sdlc.domain.auth.*;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.time.Instant;
import java.util.UUID;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
abstract class GateReviewDecisionTestBase extends RuntimeIntegrationTestBase {
    @Autowired GateReviewService reviews;
    @Autowired GateReviewCycleRepository cycles;
    @Autowired GateReviewSlotRepository slots;
    @Autowired ExecutionNodeExecutionRepository executions;
    GateInstanceEntity gate;
    RunEntity run;
    NodeExecutionEntity execution;
    User assignee;
    UUID teamId;
    static final String MARKER = "{\"human_approval_contract\":\"role_review_v1\"}";
    static final String FLOW = """
            {"nodes":[{"id":"approval","node_kind":"human_approval","assignee":"DEV",
              "reviewers":["QA","SA"],"on_rework":{"transition":"work"},"on_approve":{"transition":"done"}},
              {"id":"work","node_kind":"command"},{"id":"done","node_kind":"command"}]}
            """;

    @BeforeEach
    void setupDecisionFixture() {
        resetRuntimeData();
        configureRuntime(tempDir, null);
        teamId = createTeam("review-decisions").getId();
        var project = createProject("file:///unused", teamId);
        assignee = actor(TeamRole.DEV);
        run = runRepository.save(RunEntity.builder().id(UUID.randomUUID()).projectId(project.getId())
                .targetBranch("main").flowCanonicalName("review@1.0").flowSnapshotJson(FLOW)
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS).launchParamsJson(MARKER)
                .status(RunStatus.WAITING_GATE).currentNodeId("approval").featureRequest("review")
                .workspaceRoot(tempDir.toString()).createdBy("test").createdAt(Instant.now()).build());
        execution = executions.save(NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeId("approval").nodeKind("human_approval").attemptNo(1)
                .status(NodeExecutionStatus.WAITING_GATE).startedAt(Instant.now()).build());
        gate = gateInstanceRepository.save(GateInstanceEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeExecutionId(execution.getId()).nodeId("approval").gateKind(GateKind.HUMAN_APPROVAL)
                .assigneeRole("DEV").status(GateStatus.AWAITING_ASSIGNEE_DECISION)
                .payloadJson("{\"human_approval_contract\":\"role_review_v1\",\"reviewers\":[\"QA\",\"SA\"]}")
                .openedAt(Instant.now()).build());
    }

    GateReviewStateResult start(GateReviewVerdict verdict) {
        return reviews.startReview(gate.getId(), new StartGateReviewCommand(gate.getResourceVersion(), verdict,
                "initial", verdict == GateReviewVerdict.REWORK
                ? new ReworkGateCommand(null, null, "fix all", true, "new_session", null) : null,
                UUID.randomUUID()), assignee);
    }

    SubmitGateReviewDecisionCommand decision(long version, TeamRole role, GateReviewVerdict verdict) {
        return new SubmitGateReviewDecisionCommand(version, role, verdict, null, UUID.randomUUID());
    }

    User actor(TeamRole role) {
        return User.builder().id(UUID.randomUUID()).username(role.name() + UUID.randomUUID())
                .enabled(true).teamId(teamId).teamRole(role).build();
    }
    GateInstanceEntity savedGate() { return gateInstanceRepository.findById(gate.getId()).orElseThrow(); }
    GateReviewCycleEntity savedCycle() { return cycles.findByGateId(gate.getId()).orElseThrow(); }
    int receiptCount() { return jdbcTemplate.queryForObject("select count(*) from idempotency_keys", Integer.class); }
}
