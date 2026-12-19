package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.*;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.execution.port.out.*;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunStepAction.Outcome;
import ru.hgd.sdlc.application.execution.result.GateReviewStateResult;
import ru.hgd.sdlc.application.execution.result.GateReviewVoteReceipt;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.domain.auth.*;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.Mockito.clearInvocations;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
@DirtiesContext
abstract class GateReviewDecisionTestBase extends RuntimeIntegrationTestBase {
    @Autowired GateReviewService reviews;
    @Autowired GateReviewCycleRepository cycles;
    @Autowired GateReviewSlotRepository slots;
    @Autowired ExecutionNodeExecutionRepository executions;
    @Autowired RunCreationPreparationService creation;
    @Autowired OwnedGateAdmission admission;
    @Autowired RunStepService steps;
    @Autowired OwnedRunStopService stops;
    @Autowired RunWorkerQueueRepository queue;
    @Autowired OwnedGateInputRepository pendingGates;
    @Autowired WorkerRegistrationSession worker;
    // Owner ticks run explicitly to observe acceptance independently of physical application.
    @MockBean RunWakeUseCase wakeups;
    GateInstanceEntity gate;
    RunEntity run;
    NodeExecutionEntity execution;
    User assignee;
    UUID teamId;
    static final String FLOW = """
            {"nodes":[{"id":"approval","node_kind":"human_approval","assignee":"DEV",
              "reviewers":["QA","SA"],"on_rework":{"transition":"work"},"on_approve":{"transition":"done"}},
              {"id":"work","node_kind":"command"},{"id":"done","node_kind":"terminal"}]}
            """;

    @BeforeEach
    void setupDecisionFixture() throws Exception {
        resetRuntimeData();
        var remote = initGitRemoteRepoOnce().toUri().toString();
        configureRuntime(tempDir, remote);
        teamId = createTeam("review-decisions").getId();
        var project = createProject(remote, teamId);
        assignee = actor(TeamRole.DEV);
        var flow = createPublishedFlow("review-decisions", """
                id: review-decisions
                version: "1.0"
                canonical_name: review-decisions@1.0
                title: Review decisions
                start_node_id: work
                failure_node_id: done
                nodes:
                  - id: work
                    title: Work
                    type: command
                    instruction: printf 'changed\\n' > review.txt
                    execution_context: []
                    on_success: {transition: approval}
                  - id: approval
                    title: Approval
                    type: human_approval
                    assignee: DEV
                    reviewers: [QA, SA]
                    execution_context: []
                    on_approve: {transition: done}
                    on_rework: {transition: work}
                  - id: done
                    title: Done
                    type: terminal
                    execution_context: []
                """, "work");
        var prepared = creation.prepareRun(new CreateRunCommand(project.getId(), "main", flow.getCanonicalName(),
                "review", "run_console", "isolated_attempt_sessions", "local", "require_all_gates", null,
                Map.of(), List.of(), false, null, null, List.of("main"), Map.of(), "main", Map.of()), null);
        run = prepared.persist();
        wakeOwnedRun(run.getId());
        run = waitForRunStatus(run.getId(), Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        gate = waitForGateStatus(run.getId(), Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);
        execution = executions.findById(gate.getNodeExecutionId()).orElseThrow();
        clearInvocations(wakeups);
    }

    GateReviewStateResult start(GateReviewVerdict verdict) {
        return reviews.startReview(gate.getId(), new StartGateReviewCommand(gate.getResourceVersion(), verdict,
                "initial", verdict == GateReviewVerdict.REWORK
                ? new ReworkGateCommand(null, null, "fix all", true, "new_session", null) : null,
                UUID.randomUUID()), assignee);
    }

    OperationGateway.Response<GateReviewVoteReceipt> vote(UUID gateId, SubmitGateReviewDecisionCommand command, User reviewer) {
        return reviews.acceptOwnedReviewDecision(gateId, command, reviewer).orElseThrow();
    }

    SubmitGateReviewDecisionCommand decision(long version, TeamRole role, GateReviewVerdict verdict) {
        return new SubmitGateReviewDecisionCommand(version, role, verdict, null, UUID.randomUUID());
    }

    User actor(TeamRole role) {
        return User.builder().id(UUID.randomUUID()).username(role.name().replace("_", "") + UUID.randomUUID().toString().replace("-", ""))
                .enabled(true).teamId(teamId).teamRole(role).build();
    }

    GateInstanceEntity savedGate() { return gateInstanceRepository.findById(gate.getId()).orElseThrow(); }
    GateReviewCycleEntity savedCycle() { return cycles.findByGateId(gate.getId()).orElseThrow(); }
    RunEntity savedRun() { return runRepository.findById(run.getId()).orElseThrow(); }
    int receiptCount() { return jdbcTemplate.queryForObject("select count(*) from idempotency_keys", Integer.class); }
    RunWork ownedWork() { return queue.findOwnedRun(worker.identity(), run.getId()).orElseThrow().fence(); }
    boolean apply() {
        Outcome outcome = steps.processOwnedTickStep(ownedWork());
        return outcome == Outcome.ADVANCED || outcome == Outcome.PAUSED;
    }
    UUID pendingGate() { return pendingGates.pendingGateId(run.getId()).orElse(null); }
    Path repository() { return Path.of(run.getWorkspaceRoot()).resolve("main"); }

    RunEntity stop() {
        stops.requestStop(run.getId(), null, locked -> {});
        wakeOwnedRun(run.getId());
        return waitForRunStatus(run.getId(), Duration.ofSeconds(10), RunStatus.CANCELLED);
    }
}
