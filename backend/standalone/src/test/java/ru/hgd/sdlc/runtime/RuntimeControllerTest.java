package ru.hgd.sdlc.runtime;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import ru.hgd.sdlc.adapters.persistence.execution.RunScheduleJpaRepository;
import ru.hgd.sdlc.adapters.persistence.execution.RunWorkspaceCleanupLogJpaRepository;
import ru.hgd.sdlc.adapters.persistence.serverstate.ServerMetricSampleJpaRepository;
import ru.hgd.sdlc.application.serverstate.service.ServerMetricQueryService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.HumanTakeoverTxService;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCommandUseCase;
import ru.hgd.sdlc.application.execution.port.in.RunCreationUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.support.GateApproveCommitService;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleOverlapStrategy;
import ru.hgd.sdlc.domain.execution.RunScheduleStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.RunWorkspaceCleanupLogEntity;
import ru.hgd.sdlc.domain.execution.WorkspaceCleanupReason;
import ru.hgd.sdlc.domain.serverstate.ServerMetricSampleEntity;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class RuntimeControllerTest extends RuntimeIntegrationTestBase {
    @Autowired
    private RunScheduleJpaRepository runScheduleJpaRepository;

    @Autowired
    private RunWorkspaceCleanupLogJpaRepository cleanupLogJpaRepository;

    @Autowired
    private ServerMetricSampleJpaRepository serverMetricSampleJpaRepository;

    @SpyBean
    private ExecutionCommandUseCase executionCommandUseCase;

    @Autowired
    private RunCreationUseCase runCreation;

    @SpyBean
    private RunStateTxService runStateTxService;

    @SpyBean
    private HumanTakeoverTxService takeoverTransactions;

    @SpyBean
    private GateApproveCommitService gateApproveCommitService;

    @SpyBean
    private ExecutionAuditEventRepository spiedAuditEventRepository;

    @Autowired
    private ExecutionNodeExecutionRepository nodeExecutionRepository;


    @Autowired
    private RunRepositoryRepository runRepositoryRepository;

    @Autowired
    private RuntimeIntegrationTestConfig.ControllableTaskExecutor controllableTaskExecutor;

    private String token;
    private Project project;

    @BeforeEach
    void setUp() throws Exception {
        controllableTaskExecutor.acceptSubmissions();
        resetRuntimeData();
        var remoteRepo = initGitRemoteRepoOnce();
        String repoUrl = remoteRepo.toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), repoUrl);
        token = loginAsTestUser();
        project = createProject(repoUrl);
    }

    @Test
    void unauthenticatedGetRunsReturns401() throws Exception {
        mockMvc.perform(get("/api/runs"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void unauthenticatedGetRunByIdReturns401() throws Exception {
        mockMvc.perform(get("/api/runs/{runId}", UUID.randomUUID()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void unauthenticatedPostGateApproveReturns401() throws Exception {
        mockMvc.perform(post("/api/gates/{gateId}/approve", UUID.randomUUID())
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void concurrentApproveWithSameVersionCommitsDecisionExactlyOnce() throws Exception {
        var flow = createPublishedFlow(
                "ctrl-concurrent-gate-approve",
                approvalFlowYaml("ctrl-concurrent-gate-approve"),
                "implement-change"
        );
        UUID runId = createRunViaApi(
                token,
                project.getId(),
                flow.getCanonicalName(),
                "Approve once under concurrent requests"
        );
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        CountDownLatch firstAtGit = new CountDownLatch(1);
        CountDownLatch releaseFirstGit = new CountDownLatch(1);
        CountDownLatch secondAtGit = new CountDownLatch(1);
        CountDownLatch releaseSecondGit = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        org.mockito.Mockito.doAnswer(invocation -> {
            int call = calls.incrementAndGet();
            if (call == 1) {
                firstAtGit.countDown();
                Assertions.assertTrue(releaseFirstGit.await(10, TimeUnit.SECONDS));
            } else if (call == 2) {
                secondAtGit.countDown();
                Assertions.assertTrue(releaseSecondGit.await(10, TimeUnit.SECONDS));
            }
            return invocation.callRealMethod();
        }).when(gateApproveCommitService).commitApproveRepositories(
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any()
        );
        org.mockito.Mockito.clearInvocations(executionCommandUseCase);

        String requestJson = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", gate.getResourceVersion(),
                "comment", "Approve concurrently"
        ));
        CompletableFuture<MvcResult> first = CompletableFuture.supplyAsync(
                () -> approveGateRequest(gate.getId(), requestJson)
        );
        Assertions.assertTrue(firstAtGit.await(10, TimeUnit.SECONDS));
        CompletableFuture<MvcResult> second = CompletableFuture.supplyAsync(
                () -> approveGateRequest(gate.getId(), requestJson)
        );

        boolean secondReachedGitWhileFirstHeld = secondAtGit.await(250, TimeUnit.MILLISECONDS);
        releaseFirstGit.countDown();
        MvcResult firstResult = first.get(10, TimeUnit.SECONDS);
        releaseSecondGit.countDown();
        MvcResult secondResult = second.get(10, TimeUnit.SECONDS);

        Assertions.assertFalse(
                secondReachedGitWhileFirstHeld,
                "same-run approval must be serialized before read-side validation and Git"
        );
        Assertions.assertEquals(200, firstResult.getResponse().getStatus());
        Assertions.assertEquals(409, secondResult.getResponse().getStatus());
        org.mockito.Mockito.verify(gateApproveCommitService, org.mockito.Mockito.times(1))
                .commitApproveRepositories(
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any()
                );
        org.mockito.Mockito.verify(gateApproveCommitService).commitApproveRepositories(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq("test"),
                org.mockito.ArgumentMatchers.argThat(identity ->
                        identity.mode() == ru.hgd.sdlc.domain.project.GateCommitIdentityMode.TECHNICAL
                                && "Runtime Test".equals(identity.authorName())));

        List<AuditEventEntity> auditEvents = auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId);
        Assertions.assertEquals(1L, auditEvents.stream()
                .filter(event -> "gate_approve_commit_created".equals(event.getEventType()))
                .count());
        Assertions.assertEquals(1L, auditEvents.stream()
                .filter(event -> AuditEvent.GATE_APPROVED.equals(event.getEventType()))
                .count());
        Assertions.assertEquals(1L, auditEvents.stream()
                .filter(event -> "transition_applied".equals(event.getEventType()))
                .filter(event -> {
                    try {
                        return "on_approve".equals(objectMapper.readTree(event.getPayloadJson())
                                .path("transition").asText());
                    } catch (Exception ex) {
                        throw new AssertionError(ex);
                    }
                })
                .count());
        org.mockito.Mockito.verify(executionCommandUseCase, org.mockito.Mockito.times(1))
                .dispatchProcessRunStep(runId, run.getDebugContinuationEpoch());

        String approvalOperationMarkers = runCommand(
                Path.of(run.getWorkspaceRoot()).resolve("main"),
                "git",
                "log",
                "--format=%(trailers:key=HGSDLC-Approval-Operation,valueonly)"
        );
        Assertions.assertEquals(
                1L,
                approvalOperationMarkers.lines().filter(line -> !line.isBlank()).count()
        );
    }

    @Test
    void ordinaryApprovalLateAuditFailureRollsBackGateNodeRunScheduleAndAudits() throws Exception {
        var flow = createPublishedFlow(
                "ctrl-atomic-gate-approve",
                approvalFlowYaml("ctrl-atomic-gate-approve"),
                "implement-change"
        );
        UUID runId = createRunViaApi(
                token,
                project.getId(),
                flow.getCanonicalName(),
                "Rollback ordinary approval as one aggregate"
        );
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);
        long auditCountBefore = auditEventRepository.countByRunId(runId);

        org.mockito.Mockito.doThrow(new RuntimeException("simulated transition audit failure"))
                .when(spiedAuditEventRepository).save(org.mockito.ArgumentMatchers.argThat(
                        event -> "transition_applied".equals(event.getEventType())
                ));

        MvcResult failed = approveGateRequest(gate.getId(), objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", gate.getResourceVersion(),
                "comment", "Approve atomically"
        )));

        Assertions.assertEquals(500, failed.getResponse().getStatus());
        Assertions.assertEquals(RunStatus.WAITING_GATE, runRepository.findById(runId).orElseThrow().getStatus());
        Assertions.assertEquals(
                GateStatus.AWAITING_ASSIGNEE_DECISION,
                gateInstanceRepository.findById(gate.getId()).orElseThrow().getStatus()
        );
        Assertions.assertEquals(
                NodeExecutionStatus.WAITING_GATE,
                nodeExecutionRepository.findById(gate.getNodeExecutionId()).orElseThrow().getStatus()
        );
        Assertions.assertEquals(auditCountBefore, auditEventRepository.countByRunId(runId));
        org.mockito.Mockito.verify(executionCommandUseCase, org.mockito.Mockito.never())
                .dispatchProcessRunStep(runId);
        org.mockito.Mockito.verify(executionCommandUseCase, org.mockito.Mockito.never())
                .dispatchProcessRunStep(org.mockito.ArgumentMatchers.eq(runId), org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void approvalAndReworkWithSameVersionAreSerializedBeforeGitAndDecisionContext() throws Exception {
        var flow = createPublishedFlow(
                "ctrl-approve-rework-race",
                approvalFlowYaml("ctrl-approve-rework-race"),
                "implement-change"
        );
        UUID runId = createRunViaApi(
                token,
                project.getId(),
                flow.getCanonicalName(),
                "Approval wins while holding run workflow lock"
        );
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);
        CountDownLatch approvalAtGit = new CountDownLatch(1);
        CountDownLatch releaseApprovalGit = new CountDownLatch(1);
        org.mockito.Mockito.doAnswer(invocation -> {
            approvalAtGit.countDown();
            Assertions.assertTrue(releaseApprovalGit.await(10, TimeUnit.SECONDS));
            return invocation.callRealMethod();
        }).when(gateApproveCommitService).commitApproveRepositories(
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any()
        );

        CompletableFuture<MvcResult> approval = CompletableFuture.supplyAsync(
                () -> approveGateRequest(gate.getId(), approvalRequestJson(gate, "Approve"))
        );
        Assertions.assertTrue(approvalAtGit.await(10, TimeUnit.SECONDS));
        CompletableFuture<MvcResult> rework = CompletableFuture.supplyAsync(
                () -> reworkGateRequest(gate.getId(), reworkRequestJson(gate, "Rework"))
        );

        boolean reworkCompletedWhileApprovalHeld = rework.isDone()
                || waitUntilDone(rework, 750, TimeUnit.MILLISECONDS);
        releaseApprovalGit.countDown();
        MvcResult approvalResult = approval.get(10, TimeUnit.SECONDS);
        MvcResult reworkResult = rework.get(10, TimeUnit.SECONDS);

        Assertions.assertFalse(reworkCompletedWhileApprovalHeld);
        Assertions.assertEquals(200, approvalResult.getResponse().getStatus());
        Assertions.assertEquals(409, reworkResult.getResponse().getStatus());
        Assertions.assertEquals(
                GateStatus.APPROVED,
                gateInstanceRepository.findById(gate.getId()).orElseThrow().getStatus()
        );
    }

    @Test
    void takeoverStartAndApprovalUseTheSameRunWorkflowLock() throws Exception {
        var flow = createPublishedFlow(
                "ctrl-start-approve-race",
                approvalFlowYaml("ctrl-start-approve-race"),
                "implement-change"
        );
        UUID runId = createRunViaApi(
                token,
                project.getId(),
                flow.getCanonicalName(),
                "Takeover start wins while holding run workflow lock"
        );
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);
        CountDownLatch startAtAggregate = new CountDownLatch(1);
        CountDownLatch releaseStartAggregate = new CountDownLatch(1);
        CountDownLatch approvalAtGit = new CountDownLatch(1);
        org.mockito.Mockito.doAnswer(invocation -> {
            startAtAggregate.countDown();
            Assertions.assertTrue(releaseStartAggregate.await(10, TimeUnit.SECONDS));
            return invocation.callRealMethod();
        }).when(takeoverTransactions).startHumanTakeover(org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.doAnswer(invocation -> {
            approvalAtGit.countDown();
            return invocation.callRealMethod();
        }).when(gateApproveCommitService).commitApproveRepositories(
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any()
        );

        CompletableFuture<MvcResult> start = CompletableFuture.supplyAsync(
                () -> startTakeoverRequest(gate.getId(), gate.getResourceVersion())
        );
        Assertions.assertTrue(startAtAggregate.await(10, TimeUnit.SECONDS));
        CompletableFuture<MvcResult> approval = CompletableFuture.supplyAsync(
                () -> approveGateRequest(gate.getId(), approvalRequestJson(gate, "Approve"))
        );

        boolean approvalReachedGitWhileStartHeld = approvalAtGit.await(250, TimeUnit.MILLISECONDS);
        releaseStartAggregate.countDown();
        MvcResult startResult = start.get(10, TimeUnit.SECONDS);
        MvcResult approvalResult = approval.get(10, TimeUnit.SECONDS);

        Assertions.assertFalse(approvalReachedGitWhileStartHeld);
        Assertions.assertEquals(200, startResult.getResponse().getStatus());
        Assertions.assertEquals(409, approvalResult.getResponse().getStatus());
        Assertions.assertEquals(
                GateStatus.TAKEOVER_IN_PROGRESS,
                gateInstanceRepository.findById(gate.getId()).orElseThrow().getStatus()
        );
        org.mockito.Mockito.verify(gateApproveCommitService, org.mockito.Mockito.never())
                .commitApproveRepositories(
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any()
                );
    }

    @Test
    void takeoverStartAuditFailureRollsBackDatabaseAggregateAndRetryIsSafe() throws Exception {
        var flow = createPublishedFlow(
                "ctrl-start-audit-rollback",
                approvalFlowYaml("ctrl-start-audit-rollback"),
                "implement-change"
        );
        UUID runId = createRunViaApi(
                token,
                project.getId(),
                flow.getCanonicalName(),
                "Retry takeover start after audit failure"
        );
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);
        long auditCountBefore = auditEventRepository.countByRunId(runId);
        org.mockito.Mockito.doThrow(new RuntimeException("simulated start audit failure"))
                .when(spiedAuditEventRepository).save(org.mockito.ArgumentMatchers.argThat(
                        event -> AuditEvent.HUMAN_TAKEOVER_STARTED.equals(event.getEventType())
                ));

        MvcResult failed = startTakeoverRequest(gate.getId(), gate.getResourceVersion());

        Assertions.assertEquals(500, failed.getResponse().getStatus());
        Assertions.assertEquals(RunStatus.WAITING_GATE, runRepository.findById(runId).orElseThrow().getStatus());
        GateInstanceEntity gateAfterFailure = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        Assertions.assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, gateAfterFailure.getStatus());
        Assertions.assertEquals(gate.getResourceVersion(), gateAfterFailure.getResourceVersion());
        Assertions.assertEquals(auditCountBefore, auditEventRepository.countByRunId(runId));

        org.mockito.Mockito.doCallRealMethod().when(spiedAuditEventRepository).save(
                org.mockito.ArgumentMatchers.argThat(
                        event -> AuditEvent.HUMAN_TAKEOVER_STARTED.equals(event.getEventType())
                )
        );
        MvcResult retried = startTakeoverRequest(gate.getId(), gate.getResourceVersion());

        Assertions.assertEquals(200, retried.getResponse().getStatus());
        Assertions.assertEquals(RunStatus.HUMAN_TAKEOVER, runRepository.findById(runId).orElseThrow().getStatus());
        Assertions.assertEquals(1L, auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId).stream()
                .filter(event -> AuditEvent.HUMAN_TAKEOVER_STARTED.equals(event.getEventType()))
                .count());
    }

    @Test
    void reworkTransitionAuditFailureRollsBackDecisionAggregate() throws Exception {
        var flow = createPublishedFlow(
                "ctrl-rework-audit-rollback",
                approvalFlowYaml("ctrl-rework-audit-rollback"),
                "implement-change"
        );
        UUID runId = createRunViaApi(
                token,
                project.getId(),
                flow.getCanonicalName(),
                "Rollback rework as one aggregate"
        );
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);
        long auditCountBefore = auditEventRepository.countByRunId(runId);
        org.mockito.Mockito.doThrow(new RuntimeException("simulated rework transition audit failure"))
                .when(spiedAuditEventRepository).save(org.mockito.ArgumentMatchers.argThat(
                        event -> "transition_applied".equals(event.getEventType())
                ));

        MvcResult failed = reworkGateRequest(gate.getId(), reworkRequestJson(gate, "Rework atomically"));

        Assertions.assertEquals(500, failed.getResponse().getStatus());
        Assertions.assertEquals(RunStatus.WAITING_GATE, runRepository.findById(runId).orElseThrow().getStatus());
        Assertions.assertEquals(
                GateStatus.AWAITING_ASSIGNEE_DECISION,
                gateInstanceRepository.findById(gate.getId()).orElseThrow().getStatus()
        );
        Assertions.assertEquals(
                NodeExecutionStatus.WAITING_GATE,
                nodeExecutionRepository.findById(gate.getNodeExecutionId()).orElseThrow().getStatus()
        );
        Assertions.assertEquals(auditCountBefore, auditEventRepository.countByRunId(runId));
        org.mockito.Mockito.verify(executionCommandUseCase, org.mockito.Mockito.never())
                .dispatchProcessRunStep(runId);
        org.mockito.Mockito.verify(executionCommandUseCase, org.mockito.Mockito.never())
                .dispatchProcessRunStep(org.mockito.ArgumentMatchers.eq(runId), org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void overviewReturnsOnlyOwnTeamRunsAndAuditCountsForTeamUser() throws Exception {
        var team = createTeam("overview-team");
        String teamToken = teamUserToken(team.getId(), TeamRole.TEAM_MEMBER);
        Project ownProject = createProject(projectRepoUrl(project), team.getId());

        RunEntity ownActiveRun = persistRun(ownProject, "overview-own-active@1.0", Instant.now().minusSeconds(300), RunStatus.RUNNING, false);
        RunEntity ownFailedRun = persistRun(ownProject, "overview-own-failed@1.0", Instant.now().minusSeconds(600), RunStatus.FAILED, false);
        RunEntity foreignRun = persistRun(project, "overview-foreign@1.0", Instant.now().minusSeconds(60), RunStatus.RUNNING, false);

        persistAuditEvent(ownActiveRun.getId(), Instant.now().minusSeconds(240), "run_started");
        persistAuditEvent(ownFailedRun.getId(), Instant.now().minusSeconds(540), "run_failed");
        persistAuditEvent(foreignRun.getId(), Instant.now().minusSeconds(30), "run_started");

        var result = mockMvc.perform(get("/api/overview")
                        .header("Authorization", "Bearer " + teamToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.metrics.active_runs").value(1))
                .andExpect(jsonPath("$.data.metrics.failed_runs_24h").value(1))
                .andExpect(jsonPath("$.data.metrics.audit_events_24h").value(2))
                .andReturn();

        JsonNode recentRuns = parseJson(readBody(result)).path("data").path("recent_runs");
        List<String> recentRunIds = List.of(
                recentRuns.get(0).path("run_id").asText(),
                recentRuns.get(1).path("run_id").asText()
        );
        assertTrue(recentRunIds.contains(ownActiveRun.getId().toString()));
        assertTrue(recentRunIds.contains(ownFailedRun.getId().toString()));
        assertFalse(recentRunIds.contains(foreignRun.getId().toString()));
    }

    @Test
    void getNonExistentRunReturns404() throws Exception {
        mockMvc.perform(get("/api/runs/{runId}", UUID.randomUUID())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
    }

    @Test
    void acpProcessStatusReturnsSnapshotForPlatformOperator() throws Exception {
        mockMvc.perform(get("/api/runtime/acp/processes")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.max_live_processes").value(4))
                .andExpect(jsonPath("$.data.live_processes").value(0))
                .andExpect(jsonPath("$.data.benchmark_live_sessions").value(0))
                .andExpect(jsonPath("$.data.pool.occupied").value(0))
                .andExpect(jsonPath("$.data.pool.benchmark_limit").value(1))
                .andExpect(jsonPath("$.data.by_agent").isMap())
                .andExpect(jsonPath("$.data.processes").isArray());
    }

    @Test
    void acpProcessStatusRejectsNonPlatformUser() throws Exception {
        var team = createTeam("acp-status");
        String teamToken = teamUserToken(team.getId(), TeamRole.TEAM_MEMBER);

        mockMvc.perform(get("/api/runtime/acp/processes")
                        .header("Authorization", "Bearer " + teamToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void getRunReturnsOwningTeamMetadata() throws Exception {
        var team = createTeam("run-team");
        Project ownProject = createProject(projectRepoUrl(project), team.getId());
        RunEntity run = persistRun(ownProject, "run-team-flow@1.0", Instant.now().minusSeconds(90), RunStatus.COMPLETED, false);

        mockMvc.perform(get("/api/runs/{runId}", run.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.team_id").value(team.getId().toString()))
                .andExpect(jsonPath("$.data.team_name").value(team.getName()))
                .andExpect(jsonPath("$.data.worker_id").hasJsonPath());
    }

    @Test
    void launchParamsReturnsFullLaunchTemplate() throws Exception {
        var flow = createPublishedFlow("ctrl-launch-params-flow", terminalOnlyFlowYaml("ctrl-launch-params-flow"), "complete");
        jdbcTemplate.update(
                """
                INSERT INTO project_repositories (
                    id, project_id, alias, repo_url, default_branch, created_at, updated_at, resource_version
                )
                VALUES (?, ?, 'api', ?, 'develop', ?, ?, 0)
                """,
                UUID.randomUUID(),
                project.getId(),
                projectRepoUrl(project),
                Instant.now(),
                Instant.now()
        );
        jdbcTemplate.update(
                """
                INSERT INTO project_repositories (
                    id, project_id, alias, repo_url, default_branch, created_at, updated_at, resource_version
                )
                VALUES (?, ?, 'zz-docs', ?, 'master', ?, ?, 0)
                """,
                UUID.randomUUID(),
                project.getId(),
                projectRepoUrl(project),
                Instant.now(),
                Instant.now()
        );

        mockMvc.perform(put("/api/projects/{projectId}/webhooks/settings", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("outbound_enabled", true))))
                .andExpect(status().isOk());
        MvcResult hookResult = mockMvc.perform(post("/api/projects/{projectId}/webhooks/outbound", project.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "launch-params-hook",
                                "display_name", "Launch params hook",
                                "url", "https://ci.example.com/hook",
                                "method", "POST",
                                "event", "RUN_COMPLETED",
                                "header_name", "X-API-Key",
                                "token", "secret"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID hookId = UUID.fromString(objectMapper.readTree(hookResult.getResponse().getContentAsString())
                .path("data")
                .path("id")
                .asText());

        String body = objectMapper.writeValueAsString(Map.ofEntries(
                Map.entry("project_id", project.getId()),
                Map.entry("flow_canonical_name", flow.getCanonicalName()),
                Map.entry("feature_request", "Launch params test"),
                Map.entry("launch_source", "run_console"),
                Map.entry("ai_session_mode", "isolated_attempt_sessions"),
                Map.entry("publish_mode", "local"),
                Map.entry("gate_mode", "require_po_gates_only"),
                Map.entry("env", Map.of("ticket", "ABC-1")),
                Map.entry("outbound_hooks", List.of(Map.of("hook_id", hookId))),
                Map.entry("repository_aliases", List.of("api")),
                Map.entry("flow_repository_alias", "api"),
                Map.entry("repository_branch_overrides", Map.of("api", "release/api"))
        ));

        MvcResult createResult = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        UUID runId = UUID.fromString(objectMapper.readTree(createResult.getResponse().getContentAsString())
                .path("data")
                .path("run_id")
                .asText());

        assertLaunchParamsFullTemplate(runId, hookId, flow.getCanonicalName(), true);

        // runs created before launch_params_json (and benchmark runs) reconstruct from run state
        jdbcTemplate.update("UPDATE runs SET launch_params_json = NULL WHERE id = ?", runId);
        assertLaunchParamsFullTemplate(runId, hookId, flow.getCanonicalName(), false);
    }

    @Test
    void launchParamsOmitRemovedPrCommitStrategy() throws Exception {
        var flow = createPublishedFlow("ctrl-launch-params-pr-flow", terminalOnlyFlowYaml("ctrl-launch-params-pr-flow"), "complete");

        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Launch params PR test",
                "launch_source", "run_console",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "pr"
        ));

        MvcResult createResult = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        UUID runId = UUID.fromString(objectMapper.readTree(createResult.getResponse().getContentAsString())
                .path("data")
                .path("run_id")
                .asText());

        mockMvc.perform(get("/api/runs/{runId}/launch-params", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.publish_mode").value("pr"))
                .andExpect(jsonPath("$.data.pr_commit_strategy").doesNotExist())
                .andExpect(jsonPath("$.data.repository_alias_mapping").exists())
                .andExpect(jsonPath("$.data.repository_alias_mapping").isEmpty());
    }

    /**
     * Старые снапшоты читаются ленивым ObjectMapper'ом приложения (без аннотаций на
     * RunLaunchSnapshot), поэтому проверяем именно внедрённый бин: unit-тест собирает
     * свой маппер и не поймал бы включение FAIL_ON_UNKNOWN_PROPERTIES в конфиге.
     * featureRequest в снапшоте отличается от значения в строке рана — так видно, что
     * ответ пришёл из снапшота, а не из молчаливого фолбэка reconstruct().
     */
    @Test
    void launchParamsReadLegacySnapshotWithRemovedAndUnknownFields() throws Exception {
        var flow = createPublishedFlow("ctrl-launch-params-legacy-snapshot-flow",
                terminalOnlyFlowYaml("ctrl-launch-params-legacy-snapshot-flow"), "complete");

        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Entity feature request",
                "launch_source", "run_console",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local"
        ));

        MvcResult createResult = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        UUID runId = UUID.fromString(objectMapper.readTree(createResult.getResponse().getContentAsString())
                .path("data")
                .path("run_id")
                .asText());

        jdbcTemplate.update(
                "UPDATE runs SET launch_params_json = ? WHERE id = ?",
                """
                {"featureRequest":"From legacy snapshot","aiSessionMode":"isolated_attempt_sessions",
                 "publishMode":"local","gateMode":"require_all_gates","prCommitStrategy":"squash",
                 "unexpectedField":true,"debugMode":false}
                """,
                runId
        );

        mockMvc.perform(get("/api/runs/{runId}/launch-params", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.feature_request").value("From legacy snapshot"))
                .andExpect(jsonPath("$.data.publish_mode").value("local"))
                .andExpect(jsonPath("$.data.pr_commit_strategy").doesNotExist());
    }

    @Test
    void launchParamsReconstructsLegacyRunWithMultiRepoSelection() throws Exception {
        var flow = createPublishedFlow("ctrl-launch-params-legacy-flow", terminalOnlyFlowYaml("ctrl-launch-params-legacy-flow"), "complete");
        jdbcTemplate.update(
                """
                INSERT INTO project_repositories (
                    id, project_id, alias, repo_url, default_branch, created_at, updated_at, resource_version
                )
                VALUES (?, ?, 'api', ?, 'develop', ?, ?, 0)
                """,
                UUID.randomUUID(),
                project.getId(),
                projectRepoUrl(project),
                Instant.now(),
                Instant.now()
        );

        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Legacy launch params test",
                "launch_source", "run_console",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local",
                "repository_aliases", List.of("api", "main"),
                "flow_repository_alias", "api",
                "repository_branch_overrides", Map.of("api", "release/api")
        ));

        MvcResult createResult = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        UUID runId = UUID.fromString(objectMapper.readTree(createResult.getResponse().getContentAsString())
                .path("data")
                .path("run_id")
                .asText());

        jdbcTemplate.update("UPDATE runs SET launch_params_json = NULL WHERE id = ?", runId);

        // flow_repository_alias is not stored on legacy runs: reconstruction matches it by effective branch
        mockMvc.perform(get("/api/runs/{runId}/launch-params", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.repository_aliases[0]").value("api"))
                .andExpect(jsonPath("$.data.repository_aliases[1]").value("main"))
                .andExpect(jsonPath("$.data.repository_aliases", hasSize(2)))
                .andExpect(jsonPath("$.data.flow_repository_alias").value("api"))
                .andExpect(jsonPath("$.data.repository_branch_overrides.api").value("release/api"));
    }

    @Test
    void launchParamsRejectsProductOwner() throws Exception {
        var team = createTeam("po-launch-params");
        String productOwnerToken = teamUserToken(team.getId(), TeamRole.PRODUCT_OWNER);
        Project ownProject = createProject(projectRepoUrl(project), team.getId());
        RunEntity run = persistRun(ownProject, "po-launch-params@1.0", Instant.now().minusSeconds(120), RunStatus.COMPLETED, false);

        mockMvc.perform(get("/api/runs/{runId}/launch-params", run.getId())
                        .header("Authorization", "Bearer " + productOwnerToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void launchParamsReturns404ForForeignTeamRun() throws Exception {
        var team = createTeam("launch-params-foreign");
        String teamToken = teamUserToken(team.getId(), TeamRole.TEAM_MEMBER);
        RunEntity foreignRun = persistRun(project, "launch-params-foreign@1.0", Instant.now().minusSeconds(120), RunStatus.COMPLETED, false);

        mockMvc.perform(get("/api/runs/{runId}/launch-params", foreignRun.getId())
                        .header("Authorization", "Bearer " + teamToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void createRunReturns201WithRunId() throws Exception {
        var flow = createPublishedFlow("ctrl-create-flow", terminalOnlyFlowYaml("ctrl-create-flow"), "complete");

        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "target_branch", "main",
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Create run test",
                "launch_source", "run_console",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local"
        ));

        mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.run_id").isString())
                .andExpect(jsonPath("$.data.status").isString())
                .andExpect(jsonPath("$.data.flow_canonical_name").value(flow.getCanonicalName()));
    }

    @Test
    void createRunPersistsEnvPayload() throws Exception {
        var flow = createPublishedFlow("ctrl-env-flow", terminalOnlyFlowYaml("ctrl-env-flow"), "complete");

        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "target_branch", "main",
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Create run env test",
                "launch_source", "run_console",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local",
                "env", Map.of("ticket", "ABC-1")
        ));

        var result = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();

        UUID runId = UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data")
                .path("run_id")
                .asText());
        var run = runRepository.findById(runId).orElseThrow();
        Assertions.assertTrue(run.getEnvironmentJson() != null && run.getEnvironmentJson().contains("ticket"));
    }

    @Test
    void createRunWithUserFilesStoresThemAndExposesThemInResponses() throws Exception {
        var flow = createPublishedFlow("ctrl-user-files-flow", terminalOnlyFlowYaml("ctrl-user-files-flow"), "complete");
        byte[] specBytes = "\uFEFF# Spec\r\nline\r\n".getBytes(StandardCharsets.UTF_8);

        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "target_branch", "main",
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Create run with user files",
                "launch_source", "run_console",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local",
                "user_files", List.of(Map.of(
                        "name", "spec.md",
                        "content_base64", Base64.getEncoder().encodeToString(specBytes)
                ))
        ));

        MvcResult createResult = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        UUID runId = UUID.fromString(objectMapper.readTree(createResult.getResponse().getContentAsString())
                .path("data")
                .path("run_id")
                .asText());

        RunEntity run = runRepository.findById(runId).orElseThrow();
        Path userCtx = Path.of(run.getWorkspaceRoot()).resolve(".hgsdlc").resolve("user_ctx");
        Assertions.assertEquals("# Spec\nline\n", Files.readString(userCtx.resolve("spec.md")));
        Assertions.assertTrue(run.getContextFileManifestJson().contains(".hgsdlc/user_ctx/spec.md"));

        mockMvc.perform(get("/api/runs/{runId}", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.user_files[0]").value(".hgsdlc/user_ctx/spec.md"));

        mockMvc.perform(get("/api/runs/{runId}/launch-params", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.user_files[0]").value(".hgsdlc/user_ctx/spec.md"));

        jdbcTemplate.update("UPDATE runs SET launch_params_json = NULL WHERE id = ?", runId);
        mockMvc.perform(get("/api/runs/{runId}/launch-params", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.user_files[0]").value(".hgsdlc/user_ctx/spec.md"));

        List<AuditEventEntity> attached = auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId).stream()
                .filter(event -> "user_files_attached".equals(event.getEventType()))
                .toList();
        Assertions.assertEquals(1, attached.size());
        AuditEventEntity auditEvent = attached.getFirst();
        Assertions.assertEquals(ActorType.HUMAN, auditEvent.getActorType());
        Assertions.assertEquals("test", auditEvent.getActorId());
        JsonNode payload = objectMapper.readTree(auditEvent.getPayloadJson());
        Assertions.assertEquals("spec.md", payload.get(0).path("name").asText());
        Assertions.assertEquals(specBytes.length, payload.get(0).path("size_bytes").asLong());
        Assertions.assertEquals(ChecksumUtil.sha256(specBytes), payload.get(0).path("sha256").asText());
    }

    @Test
    void runDetailAndLaunchParamsExposeOnlyUserCtxManifestEntries() throws Exception {
        var flow = createPublishedFlow("ctrl-manifest-filter-flow", terminalOnlyFlowYaml("ctrl-manifest-filter-flow"), "complete");
        byte[] specBytes = "spec".getBytes(StandardCharsets.UTF_8);

        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "target_branch", "main",
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Create run for manifest filtering",
                "launch_source", "run_console",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local",
                "user_files", List.of(Map.of(
                        "name", "spec.md",
                        "content_base64", Base64.getEncoder().encodeToString(specBytes)
                ))
        ));

        MvcResult createResult = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        UUID runId = UUID.fromString(objectMapper.readTree(createResult.getResponse().getContentAsString())
                .path("data")
                .path("run_id")
                .asText());

        jdbcTemplate.update(
                "UPDATE runs SET context_file_manifest_json = ? WHERE id = ?",
                "[\".hgsdlc/user_ctx/spec.md\", \"nodes/ai/spec.json\"]",
                runId);

        mockMvc.perform(get("/api/runs/{runId}", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.user_files.length()").value(1))
                .andExpect(jsonPath("$.data.user_files[0]").value(".hgsdlc/user_ctx/spec.md"));

        mockMvc.perform(get("/api/runs/{runId}/launch-params", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.user_files.length()").value(1))
                .andExpect(jsonPath("$.data.user_files[0]").value(".hgsdlc/user_ctx/spec.md"));

        jdbcTemplate.update("UPDATE runs SET launch_params_json = NULL WHERE id = ?", runId);
        mockMvc.perform(get("/api/runs/{runId}/launch-params", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.user_files.length()").value(1))
                .andExpect(jsonPath("$.data.user_files[0]").value(".hgsdlc/user_ctx/spec.md"));
    }

    @Test
    void createRunWithoutUserFilesKeepsEmptyManifest() throws Exception {
        var flow = createPublishedFlow("ctrl-no-user-files-flow", terminalOnlyFlowYaml("ctrl-no-user-files-flow"), "complete");

        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "target_branch", "main",
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Create run without user files",
                "launch_source", "run_console",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local"
        ));

        MvcResult createResult = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();
        UUID runId = UUID.fromString(objectMapper.readTree(createResult.getResponse().getContentAsString())
                .path("data")
                .path("run_id")
                .asText());

        Assertions.assertEquals("[]", runRepository.findById(runId).orElseThrow().getContextFileManifestJson());
        mockMvc.perform(get("/api/runs/{runId}", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.user_files").isEmpty());
    }

    @Test
    void createRunRejectsNullUserFileEntryInsteadOfDroppingIt() throws Exception {
        var flow = createPublishedFlow("ctrl-null-user-file-flow", terminalOnlyFlowYaml("ctrl-null-user-file-flow"), "complete");

        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "target_branch", "main",
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Create run with null user file entry",
                "launch_source", "run_console",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local",
                "user_files", Arrays.asList(null, Map.of(
                        "name", "spec.md",
                        "content_base64", encodeBase64("spec")
                ))
        ));

        mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value("invalid content_base64 for user file: null"));
    }

    @Test
    void createRunWithOversizedBodyReturns400() throws Exception {
        byte[] oversized = new byte[32 * 1024 * 1024 + 1];
        Arrays.fill(oversized, (byte) 'a');

        mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(oversized))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value("request body too large"));
    }

    @Test
    void createRunWithInvalidUserFileLeavesNoRunDirectory() throws Exception {
        var flow = createPublishedFlow("ctrl-bad-user-file-flow", terminalOnlyFlowYaml("ctrl-bad-user-file-flow"), "complete");
        Path runsRoot = tempDir.resolve("workspace/runs");
        long directoriesBefore = countChildDirectories(runsRoot);

        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "target_branch", "main",
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Create run with invalid user file",
                "launch_source", "run_console",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local",
                "user_files", List.of(Map.of(
                        "name", "../evil.md",
                        "content_base64", encodeBase64("evil")
                ))
        ));

        mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value("invalid user file name: ../evil.md"));

        Assertions.assertEquals(directoriesBefore, countChildDirectories(runsRoot));
    }

    @Test
    void createRunWithRolledBackReceiptRemovesUncommittedWorkspace() throws Exception {
        var flow = createPublishedFlow("ctrl-create-rollback-flow",
                terminalOnlyFlowYaml("ctrl-create-rollback-flow"), "complete");
        var actor = userRepository.findByUsername("test").orElseThrow();
        Path runsRoot = tempDir.resolve("workspace/runs");
        long directoriesBefore = countChildDirectories(runsRoot);
        var receipt = new OperationGateway.Request<>(UUID.randomUUID().toString(), "runs.create", "test-hash",
                UUID.class);
        var command = new CreateRunCommand(project.getId(), "main", flow.getCanonicalName(),
                "Retry after creation rollback", "run_console", "isolated_attempt_sessions", "local", null, null,
                false);

        Assertions.assertThrows(IllegalStateException.class, () -> runCreation.createWithReceipt(
                receipt, project.getId(), actor, () -> {}, () -> command,
                run -> { throw new IllegalStateException("simulated failure mapping the response"); }));

        assertEquals(directoriesBefore, countChildDirectories(runsRoot));
        assertEquals(0L, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM idempotency_keys WHERE idempotency_key = ?", Long.class, receipt.key()));
    }

    private long countChildDirectories(Path root) throws Exception {
        if (!Files.exists(root)) {
            return 0;
        }
        try (var children = Files.list(root)) {
            return children.filter(Files::isDirectory).count();
        }
    }

    @Test
    void createRunFailsWhenRequiredEnvMissing() throws Exception {
        var flow = createPublishedFlow("ctrl-env-required-flow", aiEnvFlowYaml("ctrl-env-required-flow"), "ai-step");

        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "target_branch", "main",
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Create run missing env test",
                "launch_source", "run_console",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local",
                "env", Map.of("ticket", "ABC-1")
        ));

        mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value(containsString("Missing env variables: team")));
    }

    @Test
    void createRunAcceptsGateModePayload() throws Exception {
        var flow = createPublishedFlow("ctrl-gate-mode-flow", terminalOnlyFlowYaml("ctrl-gate-mode-flow"), "complete");

        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "target_branch", "main",
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Gate mode payload test",
                "launch_source", "run_console",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local",
                "gate_mode", "require_po_gates_only"
        ));

        var result = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();

        UUID runId = UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString()).path("data").path("run_id").asText());
        var run = runRepository.findById(runId).orElseThrow();
        Assertions.assertEquals(RunGateMode.REQUIRE_PO_GATES_ONLY, run.getGateMode());
    }

    @Test
    void createRunDefaultsGateModeToRequireAll() throws Exception {
        var flow = createPublishedFlow("ctrl-default-gate-mode-flow", terminalOnlyFlowYaml("ctrl-default-gate-mode-flow"), "complete");

        UUID runId = createRunViaApi(
                token,
                project.getId(),
                flow.getCanonicalName(),
                "Default gate mode payload test",
                "isolated_attempt_sessions",
                null
        );
        var run = runRepository.findById(runId).orElseThrow();
        Assertions.assertEquals(RunGateMode.REQUIRE_ALL_GATES, run.getGateMode());
    }

    @Test
    void debugRunEndpointPersistsFlowDebuggerLaunchSource() throws Exception {
        var flow = createPublishedFlow(
                "ctrl-flow-debugger-source",
                terminalOnlyFlowYaml("ctrl-flow-debugger-source"),
                "complete"
        );
        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "target_branch", "main",
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Debug draft",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local",
                "debug_mode", true
        ));

        var result = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn();

        UUID runId = UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data")
                .path("run_id")
                .asText());
        Assertions.assertEquals(
                "flow_debugger",
                runRepository.findById(runId).orElseThrow().getLaunchSource().apiValue()
        );
    }

    @Test
    void debugRunEndpointLaunchesDraftFlow() throws Exception {
        var draft = createDraftFlow(
                "ctrl-debug-draft-flow",
                terminalOnlyFlowYaml("ctrl-debug-draft-flow"),
                "complete"
        );

        var result = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "project_id", project.getId(),
                                "target_branch", "main",
                                "flow_canonical_name", draft.getCanonicalName(),
                                "feature_request", "Debug draft launch",
                                "ai_session_mode", "isolated_attempt_sessions",
                                "publish_mode", "branch",
                                "debug_mode", true
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.flow_canonical_name").value(draft.getCanonicalName()))
                .andReturn();

        UUID runId = UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data")
                .path("run_id")
                .asText());
        var run = runRepository.findById(runId).orElseThrow();
        Assertions.assertTrue(run.isDebugMode());
        Assertions.assertEquals(RunPublishMode.LOCAL, run.getPublishMode());
        Assertions.assertEquals("debug/" + runId, run.getWorkBranch());
    }

    @Test
    void debugRunForcesLocalModeAndServerNamedWorkBranch() throws Exception {
        var draft = createDraftFlow(
                "ctrl-debug-invariants-flow",
                terminalOnlyFlowYaml("ctrl-debug-invariants-flow"),
                "complete"
        );

        var result = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "project_id", project.getId(),
                                "target_branch", "main",
                                "flow_canonical_name", draft.getCanonicalName(),
                                "feature_request", "Debug invariants",
                                "ai_session_mode", "isolated_attempt_sessions",
                                "publish_mode", "local",
                                "work_branch", "release/evil",
                                "debug_mode", true
                        ))))
                .andExpect(status().isCreated())
                .andReturn();

        UUID runId = UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data")
                .path("run_id")
                .asText());
        var run = runRepository.findById(runId).orElseThrow();
        Assertions.assertEquals(RunPublishMode.LOCAL, run.getPublishMode());
        Assertions.assertEquals("debug/" + runId, run.getWorkBranch());
    }

    @Test
    void debugRunRejectsStaleDraftResourceVersion() throws Exception {
        var draft = createDraftFlow(
                "ctrl-debug-stale-draft",
                terminalOnlyFlowYaml("ctrl-debug-stale-draft"),
                "complete"
        );

        mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "project_id", project.getId(),
                                "flow_canonical_name", draft.getCanonicalName(),
                                "feature_request", "Stale draft",
                                "debug_mode", true,
                                "target_branch", "main",
                                "ai_session_mode", "isolated_attempt_sessions",
                                "publish_mode", "local",
                                "expected_draft_resource_version", draft.getResourceVersion() + 1
                        ))))
                .andExpect(status().isConflict());
    }

    @Test
    void productOwnerCannotLaunchRunConsoleEndpointEvenWhenPayloadClaimsProductUi() throws Exception {
        var team = createTeam("po-run-console");
        String productOwnerToken = teamUserToken(team.getId(), TeamRole.PRODUCT_OWNER);
        Project ownProject = createProject(projectRepoUrl(project), team.getId());
        var flow = createPublishedFlow("ctrl-po-run-console-flow", terminalOnlyFlowYaml("ctrl-po-run-console-flow"), "complete");

        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", ownProject.getId(),
                "target_branch", "main",
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "PO should not use run console endpoint",
                "launch_source", "product_ui",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local"
        ));

        mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + productOwnerToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden());
    }

    @Test
    void productOwnerCannotLaunchDirectlyFromProductUiEndpoint() throws Exception {
        var team = createTeam("po-product-ui");
        String productOwnerToken = teamUserToken(team.getId(), TeamRole.PRODUCT_OWNER);
        Project ownProject = createProject(projectRepoUrl(project), team.getId());
        var flow = createPublishedFlow("ctrl-po-product-ui-flow", terminalOnlyFlowYaml("ctrl-po-product-ui-flow"), "complete");

        String body = objectMapper.writeValueAsString(Map.of(
                "target_branch", "main",
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "PO launches from product UI endpoint",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local"
        ));

        mockMvc.perform(post("/api/projects/{projectId}/runs", ownProject.getId())
                        .header("Authorization", "Bearer " + productOwnerToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden());
    }

    @Test
    void createRunWithoutIdempotencyKeyReturns400() throws Exception {
        var flow = createPublishedFlow("ctrl-idempotency-flow", terminalOnlyFlowYaml("ctrl-idempotency-flow"), "complete");

        String body = objectMapper.writeValueAsString(Map.of(
                "project_id", project.getId(),
                "target_branch", "main",
                "flow_canonical_name", flow.getCanonicalName(),
                "feature_request", "Missing key test",
                "launch_source", "run_console",
                "ai_session_mode", "isolated_attempt_sessions",
                "publish_mode", "local"
        ));

        mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());
    }

    @Test
    void cancelRunWaitingAtGateReturns200() throws Exception {
        var flow = createPublishedFlow("ctrl-cancel-flow", approvalFlowYaml("ctrl-cancel-flow"), "implement-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Cancel test");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);

        mockMvc.perform(post("/api/runs/{runId}/cancel", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.run_id").value(runId.toString()))
                .andExpect(jsonPath("$.data.status").isString());
    }

    @Test
    void retryRunEndpointReturns200ForFailedAiAgentExecution() throws Exception {
        var flow = createPublishedFlow(
                "ctrl-retry-agent-failure-flow",
                aiAgentFailureFlowYaml("ctrl-retry-agent-failure-flow"),
                "ai-start"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Retry agent failure");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.FAILED);

        mockMvc.perform(post("/api/runs/{runId}/retry", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.run_id").value(runId.toString()));
    }

    @Test
    void retryRunEndpointReturns409ForClearedRunAndApiExposesClearedAt() throws Exception {
        RunEntity run = persistRun(project, "ctrl-retry-cleared@1.0", Instant.now().minusSeconds(600), RunStatus.FAILED, false);
        run.setErrorCode("AGENT_EXECUTION_FAILED");
        run.setClearedAt(Instant.now());
        runRepository.save(run);

        mockMvc.perform(post("/api/runs/{runId}/retry", run.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isConflict());

        mockMvc.perform(get("/api/runs/{runId}", run.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.run_id").value(run.getId().toString()))
                .andExpect(jsonPath("$.data.cleared_at").isNotEmpty());
    }

    @Test
    void resumeRunReturns409ForClearedRun() throws Exception {
        RunEntity run = persistRun(project, "ctrl-resume-cleared@1.0", Instant.now().minusSeconds(600), RunStatus.WAITING_GATE, false);
        run.setClearedAt(Instant.now());
        runRepository.save(run);

        mockMvc.perform(post("/api/runs/{runId}/resume", run.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isConflict());
    }

    @Test
    void gateApproveReturns409ForClearedRun() throws Exception {
        var flow = createPublishedFlow("ctrl-gate-cleared-flow", approvalFlowYaml("ctrl-gate-cleared-flow"), "implement-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Gate on cleared run");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        RunEntity run = runRepository.findById(runId).orElseThrow();
        run.setClearedAt(Instant.now());
        runRepository.save(run);
        MvcResult gateResult = mockMvc.perform(get("/api/runs/{runId}/gates/current", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        String gateId = objectMapper.readTree(gateResult.getResponse().getContentAsString())
                .path("data")
                .path("gate_id")
                .asText();
        long gateVersion = objectMapper.readTree(gateResult.getResponse().getContentAsString())
                .path("data")
                .path("resource_version")
                .asLong();

        mockMvc.perform(post("/api/gates/{gateId}/approve", gateId)
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("expected_gate_version", gateVersion))))
                .andExpect(status().isConflict());
    }

    @Test
    void recoverRunReturns409ForClearedRun() throws Exception {
        RunEntity run = persistRun(project, "ctrl-recover-cleared@1.0", Instant.now().minusSeconds(600), RunStatus.CRASHED, false);
        run.setClearedAt(Instant.now());
        runRepository.save(run);

        mockMvc.perform(post("/api/runs/{runId}/recover", run.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isConflict());
    }

    @Test
    void retryPublishReturns409ForClearedRun() throws Exception {
        RunEntity run = persistRun(project, "ctrl-publish-retry-cleared@1.0", Instant.now().minusSeconds(600), RunStatus.PUBLISH_FAILED, false);
        run.setClearedAt(Instant.now());
        runRepository.save(run);

        mockMvc.perform(post("/api/runs/{runId}/publish/retry", run.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isConflict());
    }

    @Test
    void failureSnapshotEndpointRequiresAuthorizationAndRejectsUnavailableRun() throws Exception {
        RunEntity run = persistRun(project, "snapshot-api-auth@1.0", Instant.now().minusSeconds(120), RunStatus.FAILED, false);
        String requestKey = UUID.randomUUID().toString();

        mockMvc.perform(post("/api/runs/{runId}/failure-snapshots", run.getId())
                        .header("Idempotency-Key", requestKey))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/runs/{runId}/failure-snapshots", run.getId())
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", requestKey))
                .andExpect(status().isConflict());
        mockMvc.perform(get("/api/runs/{runId}/failure-snapshots/latest", run.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/runs/{runId}/failure-snapshots/by-request/{requestKey}", run.getId(), requestKey)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/runs/{runId}/failure-snapshots/latest", run.getId()))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/runs/{runId}/failure-snapshots", run.getId())
                        .header("Authorization", "Bearer " + token).header("Idempotency-Key", "not-a-uuid"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/runs/{runId}/failure-snapshots/by-request/{requestKey}", run.getId(), "not-a-uuid")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/runs/{runId}/publish/force", run.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
        Assertions.assertEquals(RunStatus.FAILED, runRepository.findById(run.getId()).orElseThrow().getStatus());
        persistAuditEvent(run.getId(), Instant.now(), "publish_force_requested");
        mockMvc.perform(get("/api/runs/{runId}/audit", run.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].event_type").value("publish_force_requested"));
    }

    @Test
    void failureSnapshotOperateIsForbiddenForProductOwnerWhileReadIsAllowed() throws Exception {
        var team = createTeam("snapshot-po-team");
        String productOwnerToken = teamUserToken(team.getId(), TeamRole.PRODUCT_OWNER);
        Project ownProject = createProject(projectRepoUrl(project), team.getId());
        RunEntity run = persistRun(ownProject, "snapshot-po@1.0", Instant.now().minusSeconds(120), RunStatus.FAILED, false);
        run.setPublishMode(RunPublishMode.PR);
        runRepository.save(run);
        String key = UUID.randomUUID().toString();
        mockMvc.perform(get("/api/runs/{runId}/failure-snapshots/latest", run.getId())
                        .header("Authorization", "Bearer " + productOwnerToken))
                .andExpect(status().isNoContent());
        mockMvc.perform(post("/api/runs/{runId}/failure-snapshots", run.getId())
                        .header("Authorization", "Bearer " + productOwnerToken).header("Idempotency-Key", key))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/runs/{runId}/failure-snapshots/{operationId}/retry-push", run.getId(), UUID.randomUUID())
                        .header("Authorization", "Bearer " + productOwnerToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void failureSnapshotAvailabilityUsesRunFolderAndIgnoresErrorAndPublishStatus() throws Exception {
        RunEntity eligible = persistRun(project, "snapshot-eligible@1.0", Instant.now().minusSeconds(600), RunStatus.FAILED, false);
        eligible.setPublishMode(RunPublishMode.PR);
        eligible.setPublishStatus(RunPublishStatus.SUCCEEDED);
        eligible.setErrorCode("UNKNOWN_ERROR");
        runRepository.save(eligible);
        bindSnapshotRepository(eligible, "main", projectRepoUrl(project));
        Files.createDirectories(Path.of(eligible.getWorkspaceRoot()));

        RunEntity missingFolder = persistRun(project, "snapshot-missing-folder@1.0", Instant.now().minusSeconds(600), RunStatus.FAILED, false);
        missingFolder.setPublishMode(RunPublishMode.PR);
        runRepository.save(missingFolder);
        bindSnapshotRepository(missingFolder, "main", projectRepoUrl(project));

        RunEntity local = persistRun(project, "snapshot-local@1.0", Instant.now().minusSeconds(600), RunStatus.FAILED, false);
        bindSnapshotRepository(local, "main", projectRepoUrl(project));
        Files.createDirectories(Path.of(local.getWorkspaceRoot()));

        RunEntity cleared = persistRun(project, "snapshot-cleared@1.0", Instant.now().minusSeconds(600), RunStatus.FAILED, false);
        cleared.setPublishMode(RunPublishMode.PR);
        cleared.setClearedAt(Instant.now());
        runRepository.save(cleared);
        bindSnapshotRepository(cleared, "main", projectRepoUrl(project));
        Files.createDirectories(Path.of(cleared.getWorkspaceRoot()));

        RunEntity completed = persistRun(project, "snapshot-completed@1.0", Instant.now().minusSeconds(600), RunStatus.COMPLETED, false);
        completed.setPublishMode(RunPublishMode.PR);
        runRepository.save(completed);
        bindSnapshotRepository(completed, "main", projectRepoUrl(project));
        Files.createDirectories(Path.of(completed.getWorkspaceRoot()));

        RunEntity noRemote = persistRun(project, "snapshot-no-remote@1.0", Instant.now().minusSeconds(600), RunStatus.FAILED, false);
        noRemote.setPublishMode(RunPublishMode.PR);
        runRepository.save(noRemote);
        bindSnapshotRepository(noRemote, "main", "");
        Files.createDirectories(Path.of(noRemote.getWorkspaceRoot()));

        RunEntity humanError = persistRun(project, "snapshot-human-error@1.0", Instant.now().minusSeconds(600), RunStatus.FAILED, false);
        humanError.setPublishMode(RunPublishMode.PR);
        humanError.setErrorCode("CHECKOUT_FAILED");
        runRepository.save(humanError);
        bindSnapshotRepository(humanError, "main", projectRepoUrl(project));
        Files.createDirectories(Path.of(humanError.getWorkspaceRoot()));

        for (RunEntity run : List.of(eligible, missingFolder, local, cleared, completed, noRemote, humanError)) {
            mockMvc.perform(get("/api/runs/{runId}", run.getId())
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.failure_snapshot_available").value(run == eligible || run == humanError))
                    .andExpect(jsonPath("$.data.force_publish_available").doesNotExist());
        }
        mockMvc.perform(get("/api/runs").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.run_id=='" + eligible.getId() + "')].failure_snapshot_available").value(true));
        mockMvc.perform(post("/api/runs/{runId}/failure-snapshots", eligible.getId())
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString()))
                .andExpect(status().isConflict());
    }

    @Test
    void failureSnapshotInvalidBranchDoesNotReserveOperation() throws Exception {
        RunEntity run = failedSnapshotRun();
        String path = "/api/runs/" + run.getId() + "/failure-snapshots";
        for (String invalid : List.of("x..y", "-bad", "@{-1}", "refs/heads/dev", "a:b", "a".repeat(256),
                "main", "HEAD", "dev\n", "a.lock", "foo/.bar", "failure", "failure/" + UUID.randomUUID(),
                "failure/" + run.getId() + "/draft")) {
            snapshotPost(path, UUID.randomUUID().toString(), invalid)
                    .andExpect(status().isBadRequest());
        }
        mockMvc.perform(get(path + "/latest").header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());
        snapshotPost(path, UUID.randomUUID().toString(), "  ")
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.snapshot.branch").value("failure/" + run.getId()));
    }

    private org.springframework.test.web.servlet.ResultActions snapshotPost(String path, String key, String branch) throws Exception {
        return mockMvc.perform(post(path).header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", key).queryParam("branch", branch));
    }

    @Test
    void failureSnapshotUsesSelectedBranchAndRejectsChangedRequest() throws Exception {
        RunEntity run = failedSnapshotRun();
        String key = UUID.randomUUID().toString();
        String path = "/api/runs/" + run.getId() + "/failure-snapshots";
        for (int attempt = 0; attempt < 2; attempt++) {
            snapshotPost(path, key, "feature/71")
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.snapshot.branch").value("feature/71"))
                    .andExpect(jsonPath("$.data.snapshot.status").value("succeeded"));
        }
        for (String endpoint : List.of("latest", "by-request/" + key)) {
            mockMvc.perform(get(path + "/" + endpoint)
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.branch").value("feature/71"));
        }
        mockMvc.perform(post("/api/runs/{runId}/failure-snapshots", run.getId())
                        .header("Authorization", "Bearer " + token).header("Idempotency-Key", key))
                .andExpect(status().isConflict());
    }

    private RunEntity failedSnapshotRun() throws Exception {
        RunEntity run = persistRun(project, "snapshot-branch@1.0", Instant.now().minusSeconds(120), RunStatus.FAILED, false);
        run.setPublishMode(RunPublishMode.BRANCH);
        runRepository.save(run);
        bindSnapshotRepository(run, "main", projectRepoUrl(project));
        Path repository = Path.of(run.getWorkspaceRoot()).resolve("main");
        Files.createDirectories(repository.getParent());
        runCommand(tempDir, "git", "clone", projectRepoUrl(project), repository.toString());
        Files.writeString(repository.resolve("draft.txt"), "snapshot\n");
        return run;
    }

    @Test
    void failureSnapshotRoutesPersistResultAndReuseRequestKey() throws Exception {
        RunEntity run = persistRun(project, "snapshot-full@1.0", Instant.now().minusSeconds(120), RunStatus.FAILED, false);
        run.setPublishMode(RunPublishMode.DIRECT_PUSH);
        run.setPublishStatus(RunPublishStatus.SUCCEEDED);
        run.setErrorCode("UNKNOWN_ERROR");
        runRepository.save(run);
        bindSnapshotRepository(run, "main", projectRepoUrl(project));
        Path repository = Path.of(run.getWorkspaceRoot()).resolve("main");
        Files.createDirectories(repository.getParent());
        runCommand(tempDir, "git", "clone", projectRepoUrl(project), repository.toString());
        Files.writeString(repository.resolve("failed-change.txt"), "failed attempt\n");
        String requestKey = UUID.randomUUID().toString();

        MvcResult created = mockMvc.perform(post("/api/runs/{runId}/failure-snapshots", run.getId())
                        .header("Authorization", "Bearer " + token).header("Idempotency-Key", requestKey))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outcome").value("processed"))
                .andExpect(jsonPath("$.data.snapshot.status").value("succeeded"))
                .andExpect(jsonPath("$.data.snapshot.branch").value("failure/" + run.getId()))
                .andExpect(jsonPath("$.data.snapshot.repositories[0].alias").value("main"))
                .andExpect(jsonPath("$.data.snapshot.repositories[0].push_status").value("pushed"))
                .andReturn();
        String operationId = objectMapper.readTree(created.getResponse().getContentAsString())
                .path("data").path("snapshot").path("operation_id").asText();
        mockMvc.perform(post("/api/runs/{runId}/failure-snapshots", run.getId())
                        .header("Authorization", "Bearer " + token).header("Idempotency-Key", requestKey))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outcome").value("processed"))
                .andExpect(jsonPath("$.data.snapshot.operation_id").value(operationId));
        mockMvc.perform(post("/api/runs/{runId}/failure-snapshots", run.getId())
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outcome").value("already_pushed"))
                .andExpect(jsonPath("$.data.snapshot.operation_id").value(operationId));
        mockMvc.perform(get("/api/runs/{runId}/failure-snapshots/latest", run.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.operation_id").value(operationId));
        mockMvc.perform(get("/api/runs/{runId}/failure-snapshots/by-request/{requestKey}", run.getId(), requestKey)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.operation_id").value(operationId));
        mockMvc.perform(post("/api/runs/{runId}/failure-snapshots/{operationId}/retry-push", run.getId(), operationId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("succeeded"));
        RunEntity unchanged = runRepository.findById(run.getId()).orElseThrow();
        Assertions.assertEquals(RunStatus.FAILED, unchanged.getStatus());
        Assertions.assertEquals(RunPublishStatus.SUCCEEDED, unchanged.getPublishStatus());
    }

    @Test
    void failureSnapshotPostReportsNothingToSaveForCleanFirstTree() throws Exception {
        RunEntity run = persistRun(project, "snapshot-clean@1.0", Instant.now().minusSeconds(120), RunStatus.FAILED, false);
        run.setPublishMode(RunPublishMode.DIRECT_PUSH);
        runRepository.save(run);
        bindSnapshotRepository(run, "main", projectRepoUrl(project));
        Path repository = Path.of(run.getWorkspaceRoot()).resolve("main");
        Files.createDirectories(repository.getParent());
        runCommand(tempDir, "git", "clone", projectRepoUrl(project), repository.toString());

        mockMvc.perform(post("/api/runs/{runId}/failure-snapshots", run.getId())
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outcome").value("nothing_to_save"))
                .andExpect(jsonPath("$.data.snapshot").value(org.hamcrest.Matchers.nullValue()));
        mockMvc.perform(get("/api/runs/{runId}/failure-snapshots/latest", run.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNoContent());
    }

    @Test
    void failureSnapshotPartialResultReportsMissingRepository() throws Exception {
        RunEntity run = persistRun(project, "snapshot-partial@1.0", Instant.now().minusSeconds(120), RunStatus.FAILED, false);
        run.setPublishMode(RunPublishMode.BRANCH);
        runRepository.save(run);
        bindSnapshotRepository(run, "main", projectRepoUrl(project));
        bindSnapshotRepository(run, "missing", projectRepoUrl(project));
        Path repository = Path.of(run.getWorkspaceRoot()).resolve("main");
        Files.createDirectories(repository.getParent());
        runCommand(tempDir, "git", "clone", projectRepoUrl(project), repository.toString());
        String key = UUID.randomUUID().toString();
        mockMvc.perform(post("/api/runs/{runId}/failure-snapshots", run.getId())
                        .header("Authorization", "Bearer " + token).header("Idempotency-Key", key))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.outcome").value("processed"))
                .andExpect(jsonPath("$.data.snapshot.status").value("partial"))
                .andExpect(jsonPath("$.data.snapshot.repositories[0].push_status").value("pushed"))
                .andExpect(jsonPath("$.data.snapshot.repositories[1].push_status").value("failed"));
    }

    @Test
    void gateReworkReturns409ForClearedRun() throws Exception {
        var flow = createPublishedFlow("ctrl-gate-rework-cleared-flow", approvalFlowYaml("ctrl-gate-rework-cleared-flow"), "implement-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Rework on cleared run");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);
        RunEntity run = runRepository.findById(runId).orElseThrow();
        run.setClearedAt(Instant.now());
        runRepository.save(run);

        MvcResult rework = reworkGateRequest(gate.getId(), reworkRequestJson(gate, "Rework cleared run"));

        Assertions.assertEquals(409, rework.getResponse().getStatus());
    }

    @Test
    void gateSubmitInputReturns409ForClearedRun() throws Exception {
        var flow = createPublishedFlow("ctrl-gate-submit-cleared-flow", humanInputFlowYaml("ctrl-gate-submit-cleared-flow"), "draft-questions");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Submit input on cleared run");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_INPUT);
        RunEntity run = runRepository.findById(runId).orElseThrow();
        run.setClearedAt(Instant.now());
        runRepository.save(run);

        String submitBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", gate.getResourceVersion(),
                "comment", "Answered after cleanup",
                "artifacts", List.of(Map.of(
                        "artifact_key", "questions",
                        "path", "questions.md",
                        "scope", "run",
                        "content_base64", encodeBase64("# Questions\n\nQ1: answer\n")
                ))
        ));

        mockMvc.perform(post("/api/gates/{gateId}/submit-input", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(submitBody))
                .andExpect(status().isConflict());
    }

    @Test
    void persistedLaunchInputsRemainStableWhileRunStateChanges() {
        RunEntity run = persistRun(project, "immutable-inputs@1.0", Instant.now(), RunStatus.RUNNING, false);
        run.setFlowCanonicalName("changed@2.0");
        run.setTargetBranch("changed");
        run.setFeatureRequest("changed");
        run.setEnvironmentJson("{\"VALUE\":\"changed\"}");
        run.setCreatedBy("changed");
        run.setStatus(RunStatus.FAILED);
        runRepository.save(run);

        RunEntity persisted = runRepository.findById(run.getId()).orElseThrow();
        assertEquals("immutable-inputs@1.0", persisted.getFlowCanonicalName());
        assertEquals("main", persisted.getTargetBranch());
        assertEquals("Bulk delete test", persisted.getFeatureRequest());
        Assertions.assertNull(persisted.getEnvironmentJson());
        assertEquals("tester", persisted.getCreatedBy());
        assertEquals(RunStatus.FAILED, persisted.getStatus());
    }

    @Test
    void runListSupportsServerSidePaginationFiltersCountAndCreators() throws Exception {
        RunEntity aliceOldest = persistRun(project, "paging-flow@1.0", Instant.now().minusSeconds(500), RunStatus.FAILED, false, "alice-paging");
        RunEntity aliceMiddle = persistRun(project, "paging-flow@1.0", Instant.now().minusSeconds(400), RunStatus.COMPLETED, false, "alice-paging");
        RunEntity aliceNewest = persistRun(project, "paging-flow@1.0", Instant.now().minusSeconds(300), RunStatus.COMPLETED, false, "alice-paging");
        RunEntity bobRun = persistRun(project, "other-flow@1.0", Instant.now().minusSeconds(200), RunStatus.WAITING_GATE, false, "bob-paging");

        mockMvc.perform(get("/api/runs")
                        .param("page", "0").param("size", "2")
                        .param("created_by", "alice-paging")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].run_id").value(aliceNewest.getId().toString()))
                .andExpect(jsonPath("$.data[1].run_id").value(aliceMiddle.getId().toString()));

        mockMvc.perform(get("/api/runs")
                        .param("page", "1").param("size", "2")
                        .param("created_by", "alice-paging")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].run_id").value(aliceOldest.getId().toString()));

        mockMvc.perform(get("/api/runs")
                        .param("status", "failed")
                        .param("created_by", "alice-paging")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].run_id").value(aliceOldest.getId().toString()));

        mockMvc.perform(get("/api/runs")
                        .param("search", "other-flow")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].run_id").value(bobRun.getId().toString()));

        mockMvc.perform(get("/api/runs/count")
                        .param("created_by", "alice-paging")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.count").value(3))
                .andExpect(jsonPath("$.data.by_status.completed").value(2))
                .andExpect(jsonPath("$.data.by_status.failed").value(1));

        MvcResult creatorsResult = mockMvc.perform(get("/api/runs/creators")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        String creatorsJson = objectMapper.readTree(creatorsResult.getResponse().getContentAsString())
                .path("data").toString();
        org.junit.jupiter.api.Assertions.assertTrue(creatorsJson.contains("alice-paging"));
        org.junit.jupiter.api.Assertions.assertTrue(creatorsJson.contains("bob-paging"));
    }

    @Test
    void runListDebugModeFilterKeepsPaginationCountsAndCreatorsConsistent() throws Exception {
        RunEntity regularRun = persistRun(project, "regular-filter-flow@1.0",
                Instant.now().minusSeconds(300), RunStatus.COMPLETED, false, "regular-filter-user");
        RunEntity debugRun = persistRun(project, "debug-filter-flow@1.0",
                Instant.now().minusSeconds(200), RunStatus.FAILED, true, "debug-filter-user");

        mockMvc.perform(get("/api/runs")
                        .param("page", "0").param("size", "1")
                        .param("debug_mode", "false")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].run_id").value(regularRun.getId().toString()));

        mockMvc.perform(get("/api/runs/count")
                        .param("debug_mode", "false")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.count").value(1))
                .andExpect(jsonPath("$.data.by_status.completed").value(1))
                .andExpect(jsonPath("$.data.by_status.failed").doesNotExist());

        mockMvc.perform(get("/api/runs")
                        .param("debug_mode", "true")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].run_id").value(debugRun.getId().toString()));

        mockMvc.perform(get("/api/runs/count")
                        .param("debug_mode", "true")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.count").value(1))
                .andExpect(jsonPath("$.data.by_status.failed").value(1));

        MvcResult creatorsResult = mockMvc.perform(get("/api/runs/creators")
                        .param("debug_mode", "false")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        String creators = objectMapper.readTree(creatorsResult.getResponse().getContentAsString())
                .path("data").toString();
        assertTrue(creators.contains("regular-filter-user"));
        assertFalse(creators.contains("debug-filter-user"));
    }

    @Test
    void stoppingStatusRemainsVisibleInTheRunListAndCounts() throws Exception {
        var stopping = persistRun(project, "stop-flow@1.0", Instant.now(), RunStatus.RUNNING, false, "admin");
        persistRun(project, "running-flow@1.0", Instant.now().minusSeconds(1), RunStatus.RUNNING, false, "admin");
        jdbcTemplate.update("UPDATE runs SET status = 'STOPPING' WHERE id = ?", stopping.getId());

        mockMvc.perform(get("/api/runs")
                        .param("status", "stopping")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].run_id").value(stopping.getId().toString()))
                .andExpect(jsonPath("$.data[0].status").value("stopping"));

        mockMvc.perform(get("/api/runs/count")
                        .param("status", "stopping")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.count").value(1))
                .andExpect(jsonPath("$.data.by_status.stopping").value(1));
    }

    @Test
    void runListCountAndCreatorsAreTeamScopedForTeamUser() throws Exception {
        var team = createTeam("run-list-scope");
        String teamToken = teamUserToken(team.getId(), TeamRole.TEAM_MEMBER);
        Project ownProject = createProject(projectRepoUrl(project), team.getId());

        RunEntity ownRun = persistRun(ownProject, "scope-own-flow@1.0", Instant.now().minusSeconds(300), RunStatus.COMPLETED, false, "scope-own-creator");
        RunEntity foreignRun = persistRun(project, "scope-foreign-flow@1.0", Instant.now().minusSeconds(200), RunStatus.RUNNING, false, "scope-foreign-creator");

        MvcResult listResult = mockMvc.perform(get("/api/runs")
                        .header("Authorization", "Bearer " + teamToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].run_id").value(ownRun.getId().toString()))
                .andReturn();
        assertFalse(readBody(listResult).contains(foreignRun.getId().toString()));

        mockMvc.perform(get("/api/runs")
                        .param("search", "scope-foreign-flow")
                        .header("Authorization", "Bearer " + teamToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));

        mockMvc.perform(get("/api/runs/count")
                        .header("Authorization", "Bearer " + teamToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.count").value(1))
                .andExpect(jsonPath("$.data.by_status.completed").value(1))
                .andExpect(jsonPath("$.data.by_status.running").doesNotExist());

        MvcResult creatorsResult = mockMvc.perform(get("/api/runs/creators")
                        .header("Authorization", "Bearer " + teamToken))
                .andExpect(status().isOk())
                .andReturn();
        String creatorsJson = objectMapper.readTree(creatorsResult.getResponse().getContentAsString())
                .path("data").toString();
        assertTrue(creatorsJson.contains("scope-own-creator"));
        assertFalse(creatorsJson.contains("scope-foreign-creator"));

        mockMvc.perform(get("/api/runs")
                        .param("project_id", project.getId().toString())
                        .header("Authorization", "Bearer " + teamToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void runListToleratesUnknownStatusValuesAndOutOfRangePaging() throws Exception {
        RunEntity failedRun = persistRun(project, "edge-failed-flow@1.0", Instant.now().minusSeconds(400), RunStatus.FAILED, false);
        RunEntity completedRun = persistRun(project, "edge-completed-flow@1.0", Instant.now().minusSeconds(300), RunStatus.COMPLETED, false);

        mockMvc.perform(get("/api/runs")
                        .param("status", "failed,BOGUS")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].run_id").value(failedRun.getId().toString()));

        mockMvc.perform(get("/api/runs")
                        .param("status", "BOGUS")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));

        mockMvc.perform(get("/api/runs")
                        .param("size", "999")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));

        mockMvc.perform(get("/api/runs")
                        .param("page", "-1")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].run_id").value(completedRun.getId().toString()));

        mockMvc.perform(get("/api/runs")
                        .param("limit", "1000000")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));
    }

    @Test
    void resumeRunReturns404WhenRunBelongsToAnotherTeam() throws Exception {
        var team = createTeam("resume-team");
        String teamToken = teamUserToken(team.getId(), TeamRole.TEAM_MEMBER);

        RunEntity foreignRun = persistRun(project, "resume-foreign@1.0", Instant.now().minusSeconds(120), RunStatus.COMPLETED, false);

        mockMvc.perform(post("/api/runs/{runId}/resume", foreignRun.getId())
                        .header("Authorization", "Bearer " + teamToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void productOwnerCannotOperateOwnTeamRun() throws Exception {
        var team = createTeam("po-operate-run");
        String productOwnerToken = teamUserToken(team.getId(), TeamRole.PRODUCT_OWNER);
        Project ownProject = createProject(projectRepoUrl(project), team.getId());
        RunEntity run = persistRun(ownProject, "po-operate-run@1.0", Instant.now().minusSeconds(120), RunStatus.RUNNING, false);

        mockMvc.perform(post("/api/runs/{runId}/cancel", run.getId())
                        .header("Authorization", "Bearer " + productOwnerToken))
                .andExpect(status().isForbidden());
    }

    @Test
    void recoverRunEndpointReturnsRunningStateAndCompletesAsyncAfterCrash() throws Exception {
        var flow = createPublishedFlow("ctrl-recover-crashed-flow", terminalOnlyFlowYaml("ctrl-recover-crashed-flow"), "complete");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Recover crashed run");
        RunEntity run = runRepository.findById(runId).orElseThrow();
        run.setStatus(RunStatus.CRASHED);
        run.setErrorCode("RUNTIME_CRASHED");
        run.setErrorMessage("Run crashed after backend restart reconciliation; manual recovery is required");
        runRepository.save(run);

        mockMvc.perform(post("/api/runs/{runId}/recover", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.run_id").value(runId.toString()))
                .andExpect(jsonPath("$.data.status").value("running"));

        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);
    }

    @Test
    void startTakeoverEndpointReturnsHumanTakeover() throws Exception {
        var flow = createPublishedFlow("ctrl-start-takeover-flow", approvalFlowYaml("ctrl-start-takeover-flow"), "implement-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Start takeover");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        String body = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", gate.getResourceVersion(),
                "comment", "Take over locally",
                "takeover_mode", "local"
        ));

        mockMvc.perform(post("/api/gates/{gateId}/takeover/start", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("takeover_in_progress"))
                .andExpect(jsonPath("$.data.next_run_status").value("human_takeover"));
    }

    @Test
    void startTakeoverEndpointAcceptsTakeoverMode() throws Exception {
        var flow = createPublishedFlow("ctrl-start-takeover-mode", approvalFlowYaml("ctrl-start-takeover-mode"), "implement-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Takeover mode");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        String body = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", gate.getResourceVersion(),
                "comment", "Take over locally",
                "takeover_mode", "local"
        ));

        mockMvc.perform(post("/api/gates/{gateId}/takeover/start", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("takeover_in_progress"))
                .andExpect(jsonPath("$.data.completion_mode").value(nullValue()));
    }

    @Test
    void getRunReturnsCurrentGateDuringHumanTakeover() throws Exception {
        var flow = createPublishedFlow("ctrl-get-run-takeover-flow", approvalFlowYaml("ctrl-get-run-takeover-flow"), "implement-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Expose current gate during takeover");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        String startBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", gate.getResourceVersion(),
                "comment", "Take over locally",
                "takeover_mode", "local"
        ));

        mockMvc.perform(post("/api/gates/{gateId}/takeover/start", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(startBody))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/runs/{runId}", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("human_takeover"))
                .andExpect(jsonPath("$.data.current_gate.gate_id").value(gate.getId().toString()))
                .andExpect(jsonPath("$.data.current_gate.status").value("takeover_in_progress"))
                .andExpect(jsonPath("$.data.current_gate.payload.takeover_branch").isString())
                .andExpect(jsonPath("$.data.current_gate.payload.takeover_started_by").isString());
    }

    @Test
    void continueTakeoverEndpointReturnsQueuedAfterRemoteCommit() throws Exception {
        var flow = createPublishedFlow("ctrl-continue-takeover-flow", approvalFlowYaml("ctrl-continue-takeover-flow"), "implement-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Continue takeover");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        String startBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", gate.getResourceVersion(),
                "comment", "Take over locally",
                "takeover_mode", "ide"
        ));

        mockMvc.perform(post("/api/gates/{gateId}/takeover/start", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(startBody))
                .andExpect(status().isOk());

        GateInstanceEntity takeoverGate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        String remoteHeadSha = pushHumanTakeoverCommit(run.getWorkBranch(), "controller takeover change");

        String continueBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", takeoverGate.getResourceVersion(),
                "comment", "Continue flow",
                "expected_remote_head_sha", remoteHeadSha
        ));
        org.mockito.Mockito.clearInvocations(executionCommandUseCase);

        mockMvc.perform(post("/api/gates/{gateId}/takeover/continue", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(continueBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("approved"))
                .andExpect(jsonPath("$.data.next_run_status").value("queued"))
                .andExpect(jsonPath("$.data.transition").value("on_approve"))
                .andExpect(jsonPath("$.data.completion_mode").value("approve_and_continue"));

        org.mockito.Mockito.verify(executionCommandUseCase, org.mockito.Mockito.times(1))
                .dispatchProcessRunStep(runId, run.getDebugContinuationEpoch());
        JsonNode completionAuditPayload = objectMapper.readTree(auditEventRepository
                .findByRunIdOrderBySequenceNoAsc(runId).stream()
                .filter(event -> AuditEvent.HUMAN_TAKEOVER_COMPLETED.equals(event.getEventType()))
                .findFirst()
                .orElseThrow()
                .getPayloadJson());
        Assertions.assertEquals("approve_and_continue", completionAuditPayload.path("completion_mode").asText());
        Assertions.assertEquals("approved", completionAuditPayload.path("gate_status_after").asText());
        Assertions.assertEquals("queued", completionAuditPayload.path("run_status_after").asText());

        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);
    }

    @Test
    void continueTakeoverEndpointReturnsCommittedApprovalWhenDispatchSubmissionIsRejected() throws Exception {
        var flow = createPublishedFlow(
                "ctrl-continue-takeover-rejected-dispatch-flow",
                approvalFlowYaml("ctrl-continue-takeover-rejected-dispatch-flow"),
                "implement-change"
        );
        UUID runId = createRunViaApi(
                token, project.getId(), flow.getCanonicalName(), "Continue takeover with rejected dispatch"
        );
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);
        String startBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", gate.getResourceVersion(),
                "comment", "Take over",
                "takeover_mode", "ide"
        ));
        mockMvc.perform(post("/api/gates/{gateId}/takeover/start", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(startBody))
                .andExpect(status().isOk());
        GateInstanceEntity takeoverGate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        String remoteHeadSha = pushHumanTakeoverCommit(run.getWorkBranch(), "controller rejected dispatch change");
        String continueBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", takeoverGate.getResourceVersion(),
                "comment", "Continue flow",
                "expected_remote_head_sha", remoteHeadSha
        ));
        controllableTaskExecutor.rejectSubmissions(
                "https://alice:super-secret@example.com/repo.git /Users/alice/private/repo"
        );

        mockMvc.perform(post("/api/gates/{gateId}/takeover/continue", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(continueBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("approved"))
                .andExpect(jsonPath("$.data.next_run_status").value("queued"))
                .andExpect(jsonPath("$.data.transition").value("on_approve"))
                .andExpect(jsonPath("$.data.completion_mode").value("approve_and_continue"));

        Assertions.assertEquals(RunStatus.QUEUED, runRepository.findById(runId).orElseThrow().getStatus());
        Assertions.assertEquals(GateStatus.APPROVED, gateInstanceRepository.findById(gate.getId()).orElseThrow().getStatus());
        Assertions.assertEquals(List.of(runId), runRepository.findOldestQueuedRunIds("executor_capacity", 100));
        Assertions.assertTrue(runRepository.findOldestQueuedRunIds("acp_capacity", 100).isEmpty());
        // Simulate a later scheduler pass: the decision is already committed, only dispatch is retried.
        controllableTaskExecutor.acceptSubmissions();
        executionCommandUseCase.dispatchProcessRunStep(runId);
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);
        mockMvc.perform(get("/api/runtime/gates/{gateId}/review", gate.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.final_decision.verdict").value("APPROVE"))
                .andExpect(jsonPath("$.data.final_decision.actor_type").value("HUMAN"))
                .andExpect(jsonPath("$.data.final_decision.actor_id").value("test"));
        Assertions.assertEquals(
                1L,
                auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId).stream()
                        .filter(event -> AuditEvent.HUMAN_TAKEOVER_COMPLETED.equals(event.getEventType()))
                        .count()
        );
    }

    @Test
    void continueTakeoverEndpointWithoutApprovalReturnsGateToAwaitingDecision() throws Exception {
        var flow = createPublishedFlow("ctrl-continue-takeover-without-approval-flow", approvalFlowYaml("ctrl-continue-takeover-without-approval-flow"), "implement-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Continue takeover without approval");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        String startBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", gate.getResourceVersion(),
                "comment", "Take over",
                "takeover_mode", "ide"
        ));

        mockMvc.perform(post("/api/gates/{gateId}/takeover/start", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(startBody))
                .andExpect(status().isOk());

        GateInstanceEntity takeoverGate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        String remoteHeadSha = pushHumanTakeoverCommit(run.getWorkBranch(), "controller takeover without approval");

        String continueBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", takeoverGate.getResourceVersion(),
                "comment", "End takeover only",
                "expected_remote_head_sha", remoteHeadSha,
                "without_approval", true
        ));
        org.mockito.Mockito.clearInvocations(executionCommandUseCase);

        mockMvc.perform(post("/api/gates/{gateId}/takeover/continue", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(continueBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("awaiting_assignee_decision"))
                .andExpect(jsonPath("$.data.next_run_status").value("waiting_gate"))
                .andExpect(jsonPath("$.data.transition").value(nullValue()))
                .andExpect(jsonPath("$.data.completion_mode").value("return_to_gate"));

        org.mockito.Mockito.verify(executionCommandUseCase, org.mockito.Mockito.never())
                .dispatchProcessRunStep(runId);
        org.mockito.Mockito.verify(executionCommandUseCase, org.mockito.Mockito.never())
                .dispatchProcessRunStep(org.mockito.ArgumentMatchers.eq(runId), org.mockito.ArgumentMatchers.anyLong());

        GateInstanceEntity awaitingGate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        Assertions.assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, awaitingGate.getStatus());
        Assertions.assertNull(awaitingGate.getClosedAt());

        String approveBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", awaitingGate.getResourceVersion(),
                "comment", "Approve after takeover end"
        ));
        mockMvc.perform(post("/api/gates/{gateId}/approve", gate.getId())
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(approveBody))
                .andExpect(status().isOk());

        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);
    }

    @Test
    void continueTakeoverEndpointReturnToGateCompletionModeReturnsGateToAwaitingDecision() throws Exception {
        var flow = createPublishedFlow(
                "ctrl-continue-takeover-return-to-gate-flow",
                approvalFlowYaml("ctrl-continue-takeover-return-to-gate-flow"),
                "implement-change"
        );

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Return takeover to gate");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        String startBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", gate.getResourceVersion(),
                "comment", "Take over",
                "takeover_mode", "ide"
        ));

        mockMvc.perform(post("/api/gates/{gateId}/takeover/start", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(startBody))
                .andExpect(status().isOk());

        GateInstanceEntity takeoverGate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        String remoteHeadSha = pushHumanTakeoverCommit(run.getWorkBranch(), "controller takeover return to gate");

        String continueBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", takeoverGate.getResourceVersion(),
                "comment", "Return to gate",
                "expected_remote_head_sha", remoteHeadSha,
                "completion_mode", "return_to_gate"
        ));
        org.mockito.Mockito.clearInvocations(executionCommandUseCase);

        mockMvc.perform(post("/api/gates/{gateId}/takeover/continue", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(continueBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("awaiting_assignee_decision"))
                .andExpect(jsonPath("$.data.next_run_status").value("waiting_gate"))
                .andExpect(jsonPath("$.data.transition").value(nullValue()))
                .andExpect(jsonPath("$.data.completion_mode").value("return_to_gate"));

        org.mockito.Mockito.verify(executionCommandUseCase, org.mockito.Mockito.never())
                .dispatchProcessRunStep(runId);
        org.mockito.Mockito.verify(executionCommandUseCase, org.mockito.Mockito.never())
                .dispatchProcessRunStep(org.mockito.ArgumentMatchers.eq(runId), org.mockito.ArgumentMatchers.anyLong());
        JsonNode completionAuditPayload = objectMapper.readTree(auditEventRepository
                .findByRunIdOrderBySequenceNoAsc(runId).stream()
                .filter(event -> AuditEvent.HUMAN_TAKEOVER_COMPLETED.equals(event.getEventType()))
                .findFirst()
                .orElseThrow()
                .getPayloadJson());
        Assertions.assertEquals("return_to_gate", completionAuditPayload.path("completion_mode").asText());
        Assertions.assertEquals("awaiting_assignee_decision", completionAuditPayload.path("gate_status_after").asText());
        Assertions.assertEquals("waiting_gate", completionAuditPayload.path("run_status_after").asText());

        GateInstanceEntity awaitingGate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        Assertions.assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, awaitingGate.getStatus());
        Assertions.assertNull(awaitingGate.getClosedAt());

        String approveBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", awaitingGate.getResourceVersion(),
                "comment", "Approve after return to gate"
        ));
        mockMvc.perform(post("/api/gates/{gateId}/approve", gate.getId())
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(approveBody))
                .andExpect(status().isOk());

        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);
    }

    @Test
    void takeoverReturnWorkflowKeepsCumulativeReviewAcrossRepeatedIdeSessionsAndApprovesOnce() throws Exception {
        String acceptedHeadA = pushWorkflowCommit(
                "main",
                "Accepted baseline A",
                Map.of(
                        "file1.txt", "original file1 A\n",
                        "file2.txt", "original file2 A\n"
                )
        );
        var flow = createPublishedFlow(
                "ctrl-cumulative-takeover-review-flow",
                cumulativeTakeoverReviewFlowYaml("ctrl-cumulative-takeover-review-flow"),
                "implement-change"
        );

        UUID runId = createRunViaApi(
                token,
                project.getId(),
                flow.getCanonicalName(),
                "Review cumulative takeover changes"
        );
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);
        JsonNode openedPayload = objectMapper.readTree(gate.getPayloadJson());
        Assertions.assertEquals(acceptedHeadA, openedPayload.path("review_base_head_sha").asText());

        mockMvc.perform(post("/api/gates/{gateId}/takeover/start", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "expected_gate_version", gate.getResourceVersion(),
                                "comment", "First IDE session",
                                "takeover_mode", "ide"
                        ))))
                .andExpect(status().isOk());

        GateInstanceEntity firstActiveGate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        JsonNode firstActivePayload = objectMapper.readTree(firstActiveGate.getPayloadJson());
        String firstSessionId = firstActivePayload.path("takeover_session_id").asText();
        String handoffHeadB = firstActivePayload.path("takeover_base_head_sha").asText();
        Path repositoryRoot = Path.of(run.getWorkspaceRoot()).resolve("main");
        Assertions.assertFalse(firstSessionId.isBlank());
        Assertions.assertNotEquals(acceptedHeadA, handoffHeadB);
        Assertions.assertEquals(acceptedHeadA, firstActivePayload.path("review_base_head_sha").asText());
        Assertions.assertEquals("AI file1 B", runCommand(
                repositoryRoot, "git", "show", handoffHeadB + ":file1.txt"
        ));
        Assertions.assertEquals("AI file2 B", runCommand(
                repositoryRoot, "git", "show", handoffHeadB + ":file2.txt"
        ));

        String humanHeadC = pushWorkflowCommit(
                run.getWorkBranch(),
                "Human result C",
                Map.of(
                        "file2.txt", "human file2 C\n",
                        "file3.txt", "human file3 C\n"
                )
        );
        returnTakeoverToGate(gate.getId(), firstActiveGate.getResourceVersion(), humanHeadC, "Return C for review");
        Assertions.assertEquals(humanHeadC, runCommand(repositoryRoot, "git", "rev-parse", "HEAD"));
        Assertions.assertEquals(handoffHeadB, runCommand(repositoryRoot, "git", "rev-parse", humanHeadC + "^"));

        mockMvc.perform(get("/api/gates/{gateId}/changes", gate.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.review_base_head_sha").value(acceptedHeadA))
                .andExpect(jsonPath("$.data.git_changes", hasSize(3)))
                .andExpect(jsonPath("$.data.git_changes[*].path", containsInAnyOrder(
                        "file1.txt", "file2.txt", "file3.txt"
                )));

        mockMvc.perform(get("/api/gates/{gateId}/diff", gate.getId())
                        .param("path", "file2.txt")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.original_content").value("original file2 A\n"))
                .andExpect(jsonPath("$.data.modified_content").value("human file2 C\n"));

        GateInstanceEntity firstReturnedGate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        JsonNode firstReturnedPayload = objectMapper.readTree(firstReturnedGate.getPayloadJson());
        long startsBeforeFailedAttempt = auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId).stream()
                .filter(event -> AuditEvent.HUMAN_TAKEOVER_STARTED.equals(event.getEventType()))
                .count();
        org.mockito.Mockito.doThrow(new RuntimeException("simulated aggregate transition failure"))
                .when(takeoverTransactions).startHumanTakeover(org.mockito.ArgumentMatchers.argThat(
                        command -> runId.equals(command.runId())
                ));
        mockMvc.perform(post("/api/gates/{gateId}/takeover/start", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "expected_gate_version", firstReturnedGate.getResourceVersion(),
                                "comment", "Failed second IDE session",
                                "takeover_mode", "ide"
                        ))))
                .andExpect(status().isInternalServerError());

        GateInstanceEntity gateAfterFailedStart = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        Assertions.assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, gateAfterFailedStart.getStatus());
        Assertions.assertEquals(firstReturnedGate.getResourceVersion(), gateAfterFailedStart.getResourceVersion());
        Assertions.assertEquals(firstReturnedPayload, objectMapper.readTree(gateAfterFailedStart.getPayloadJson()));
        Assertions.assertEquals(
                RunStatus.WAITING_GATE,
                runRepository.findById(runId).orElseThrow().getStatus()
        );
        Assertions.assertEquals(
                startsBeforeFailedAttempt,
                auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId).stream()
                        .filter(event -> AuditEvent.HUMAN_TAKEOVER_STARTED.equals(event.getEventType()))
                        .count()
        );
        mockMvc.perform(get("/api/gates/{gateId}/changes", gate.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.review_base_head_sha").value(acceptedHeadA))
                .andExpect(jsonPath("$.data.git_changes", hasSize(3)))
                .andExpect(jsonPath("$.data.git_changes[*].path", containsInAnyOrder(
                        "file1.txt", "file2.txt", "file3.txt"
                )));

        org.mockito.Mockito.doCallRealMethod().when(takeoverTransactions).startHumanTakeover(
                org.mockito.ArgumentMatchers.argThat(command -> runId.equals(command.runId()))
        );
        mockMvc.perform(post("/api/gates/{gateId}/takeover/start", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "expected_gate_version", firstReturnedGate.getResourceVersion(),
                                "comment", "Second IDE session",
                                "takeover_mode", "ide"
                        ))))
                .andExpect(status().isOk());
        Assertions.assertEquals(
                startsBeforeFailedAttempt + 1,
                auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId).stream()
                        .filter(event -> AuditEvent.HUMAN_TAKEOVER_STARTED.equals(event.getEventType()))
                        .count()
        );

        GateInstanceEntity secondActiveGate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        JsonNode secondActivePayload = objectMapper.readTree(secondActiveGate.getPayloadJson());
        String secondSessionId = secondActivePayload.path("takeover_session_id").asText();
        Assertions.assertNotEquals(firstSessionId, secondSessionId);
        Assertions.assertEquals(humanHeadC, secondActivePayload.path("takeover_base_head_sha").asText());
        Assertions.assertEquals(acceptedHeadA, secondActivePayload.path("review_base_head_sha").asText());
        for (String staleField : List.of(
                "takeover_completed_by",
                "takeover_completed_at",
                "takeover_completion_mode",
                "takeover_remote_head_sha",
                "takeover_completed_repositories",
                "takeover_complete_comment"
        )) {
            Assertions.assertFalse(secondActivePayload.has(staleField), staleField);
        }

        String humanHeadD = pushWorkflowCommit(
                run.getWorkBranch(),
                "Human result D",
                Map.of("file3.txt", "human file3 D\n")
        );
        mockMvc.perform(get("/api/gates/{gateId}/changes", gate.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.review_base_head_sha").value(humanHeadC))
                .andExpect(jsonPath("$.data.git_changes", hasSize(1)))
                .andExpect(jsonPath("$.data.git_changes[0].path").value("file3.txt"));

        returnTakeoverToGate(
                gate.getId(),
                secondActiveGate.getResourceVersion(),
                humanHeadD,
                "Return D for cumulative review"
        );
        Assertions.assertEquals(humanHeadD, runCommand(repositoryRoot, "git", "rev-parse", "HEAD"));
        Assertions.assertEquals(humanHeadC, runCommand(repositoryRoot, "git", "rev-parse", humanHeadD + "^"));

        mockMvc.perform(get("/api/gates/{gateId}/changes", gate.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.review_base_head_sha").value(acceptedHeadA))
                .andExpect(jsonPath("$.data.git_changes", hasSize(3)))
                .andExpect(jsonPath("$.data.git_changes[*].path", containsInAnyOrder(
                        "file1.txt", "file2.txt", "file3.txt"
                )));

        GateInstanceEntity secondReturnedGate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        org.mockito.Mockito.clearInvocations(executionCommandUseCase);
        mockMvc.perform(post("/api/gates/{gateId}/approve", gate.getId())
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "expected_gate_version", secondReturnedGate.getResourceVersion(),
                                "comment", "Approve cumulative A to D review"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("approved"))
                .andExpect(jsonPath("$.data.next_run_status").value("queued"))
                .andExpect(jsonPath("$.data.transition").value("on_approve"));

        org.mockito.Mockito.verify(executionCommandUseCase, org.mockito.Mockito.times(1))
                .dispatchProcessRunStep(runId, run.getDebugContinuationEpoch());
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);
        String approvalOperationMarkers = runCommand(
                repositoryRoot,
                "git",
                "log",
                "--format=%(trailers:key=HGSDLC-Approval-Operation,valueonly)",
                humanHeadD + "..HEAD"
        );
        Assertions.assertEquals(
                1L,
                approvalOperationMarkers.lines().filter(line -> !line.isBlank()).count()
        );
        List<AuditEventEntity> auditEvents = auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId);
        Assertions.assertEquals(1L, auditEvents.stream()
                .filter(event -> "gate_approve_commit_created".equals(event.getEventType()))
                .count());
        Assertions.assertEquals(1L, auditEvents.stream()
                .filter(event -> AuditEvent.GATE_APPROVED.equals(event.getEventType()))
                .count());
        Assertions.assertEquals(1L, auditEvents.stream()
                .filter(event -> "transition_applied".equals(event.getEventType()))
                .filter(event -> {
                    try {
                        return "on_approve".equals(objectMapper.readTree(event.getPayloadJson())
                                .path("transition").asText());
                    } catch (Exception ex) {
                        throw new AssertionError(ex);
                    }
                })
                .count());
        Assertions.assertEquals(
                NodeExecutionStatus.SUCCEEDED,
                nodeExecutionRepository.findById(gate.getNodeExecutionId()).orElseThrow().getStatus()
        );
    }

    @Test
    void localTakeoverReturnKeepsUncommittedWorkspaceEditInReview() throws Exception {
        var flow = createPublishedFlow(
                "ctrl-local-return-review-flow",
                approvalFlowYaml("ctrl-local-return-review-flow"),
                "implement-change"
        );
        UUID runId = createRunViaApi(
                token,
                project.getId(),
                flow.getCanonicalName(),
                "Return local working tree edit"
        );
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        mockMvc.perform(post("/api/gates/{gateId}/takeover/start", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "expected_gate_version", gate.getResourceVersion(),
                                "takeover_mode", "local"
                        ))))
                .andExpect(status().isOk());

        MvcResult read = mockMvc.perform(get("/api/runs/{runId}/file", runId)
                        .param("path", "README.md")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        String baseHash = objectMapper.readTree(read.getResponse().getContentAsString())
                .path("data").path("hash").asText();
        mockMvc.perform(put("/api/runs/{runId}/file", runId)
                        .param("path", "README.md")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "content", "# Runtime integration test\nctrl test\nlocal uncommitted return\n",
                                "base_hash", baseHash
                        ))))
                .andExpect(status().isOk());

        GateInstanceEntity activeGate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        returnTakeoverToGate(gate.getId(), activeGate.getResourceVersion(), null, "Return local edit");

        RunEntity returnedRun = runRepository.findById(runId).orElseThrow();
        Assertions.assertTrue(runCommand(
                Path.of(returnedRun.getWorkspaceRoot()).resolve("main"),
                "git",
                "status",
                "--porcelain",
                "README.md"
        ).contains("README.md"));

        mockMvc.perform(get("/api/gates/{gateId}/diff", gate.getId())
                        .param("path", "README.md")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.modified_content", containsString("local uncommitted return")));
    }

    @Test
    void continueTakeoverLocalModeAcceptsWorkspaceEditsWithoutRemoteCommit() throws Exception {
        var flow = createPublishedFlow("ctrl-continue-local-takeover-flow", approvalFlowYaml("ctrl-continue-local-takeover-flow"), "implement-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Continue local takeover");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        String startBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", gate.getResourceVersion(),
                "comment", "Take over locally",
                "takeover_mode", "local"
        ));

        mockMvc.perform(post("/api/gates/{gateId}/takeover/start", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(startBody))
                .andExpect(status().isOk());

        MvcResult read = mockMvc.perform(get("/api/runs/{runId}/file", runId)
                        .param("path", "README.md")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        String baseHash = objectMapper.readTree(read.getResponse().getContentAsString())
                .path("data").path("hash").asText();

        String editBody = objectMapper.writeValueAsString(Map.of(
                "content", "seed\nctrl test\nlocal takeover edit\n",
                "base_hash", baseHash
        ));
        mockMvc.perform(put("/api/runs/{runId}/file", runId)
                        .param("path", "README.md")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(editBody))
                .andExpect(status().isOk());

        GateInstanceEntity takeoverGate = gateInstanceRepository.findById(gate.getId()).orElseThrow();
        String continueBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", takeoverGate.getResourceVersion(),
                "comment", "Continue flow"
        ));

        mockMvc.perform(post("/api/gates/{gateId}/takeover/continue", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(continueBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("approved"))
                .andExpect(jsonPath("$.data.next_run_status").value("queued"));

        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);
    }

    @Test
    void continueTakeoverEndpointRejectsExpectedVersionMismatch() throws Exception {
        var flow = createPublishedFlow("ctrl-continue-takeover-version-flow", approvalFlowYaml("ctrl-continue-takeover-version-flow"), "implement-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Continue takeover with wrong version");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        String startBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", gate.getResourceVersion(),
                "comment", "Take over locally",
                "takeover_mode", "ide"
        ));

        mockMvc.perform(post("/api/gates/{gateId}/takeover/start", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(startBody))
                .andExpect(status().isOk());

        String remoteHeadSha = pushHumanTakeoverCommit(run.getWorkBranch(), "controller takeover mismatch");
        GateInstanceEntity takeoverGate = gateInstanceRepository.findById(gate.getId()).orElseThrow();

        String continueBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", takeoverGate.getResourceVersion() + 1,
                "comment", "Continue flow",
                "expected_remote_head_sha", remoteHeadSha
        ));

        mockMvc.perform(post("/api/gates/{gateId}/takeover/continue", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(continueBody))
                .andExpect(status().isConflict());
    }

    @Test
    void continueTakeoverEndpointAllowsExplicitOverrideWithoutNewRemoteCommit() throws Exception {
        var flow = createPublishedFlow("ctrl-continue-takeover-override-flow", approvalFlowYaml("ctrl-continue-takeover-override-flow"), "implement-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Continue takeover with explicit override");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        String startBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", gate.getResourceVersion(),
                "comment", "Take over locally",
                "takeover_mode", "ide"
        ));

        mockMvc.perform(post("/api/gates/{gateId}/takeover/start", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(startBody))
                .andExpect(status().isOk());

        GateInstanceEntity takeoverGate = gateInstanceRepository.findById(gate.getId()).orElseThrow();

        String continueBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", takeoverGate.getResourceVersion(),
                "comment", "Continue flow",
                "allow_unchanged_takeover", true
        ));

        mockMvc.perform(post("/api/gates/{gateId}/takeover/continue", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(continueBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("approved"))
                .andExpect(jsonPath("$.data.next_run_status").value("queued"));

        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);
    }

    @Test
    void gateChangesShowsRemoteHumanChangesDuringTakeover() throws Exception {
        var flow = createPublishedFlow("ctrl-takeover-changes-flow", approvalFlowYaml("ctrl-takeover-changes-flow"), "implement-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Review human takeover changes");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        String startBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", gate.getResourceVersion(),
                "comment", "Take over locally",
                "takeover_mode", "ide"
        ));

        mockMvc.perform(post("/api/gates/{gateId}/takeover/start", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(startBody))
                .andExpect(status().isOk());

        pushHumanTakeoverCommit(run.getWorkBranch(), "controller takeover review");

        mockMvc.perform(get("/api/gates/{gateId}/changes", gate.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.gate_status").value("takeover_in_progress"))
                .andExpect(jsonPath("$.data.git_changes[0].path").value("README.md"))
                .andExpect(jsonPath("$.data.git_changes[0].status").value("modified"))
                .andExpect(jsonPath("$.data.git_summary.files_changed").value(1));
    }

    @Test
    void gateChangesShowsLocalWorkspaceChangesDuringLocalTakeover() throws Exception {
        var flow = createPublishedFlow("ctrl-local-takeover-changes-flow", approvalFlowYaml("ctrl-local-takeover-changes-flow"), "implement-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Review local takeover changes");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        String startBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", gate.getResourceVersion(),
                "comment", "Take over locally",
                "takeover_mode", "local"
        ));

        mockMvc.perform(post("/api/gates/{gateId}/takeover/start", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(startBody))
                .andExpect(status().isOk());

        MvcResult read = mockMvc.perform(get("/api/runs/{runId}/file", runId)
                        .param("path", "README.md")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        String baseHash = objectMapper.readTree(read.getResponse().getContentAsString())
                .path("data").path("hash").asText();

        String editBody = objectMapper.writeValueAsString(Map.of(
                "content", "seed\nctrl test\nlocal takeover review\n",
                "base_hash", baseHash
        ));
        mockMvc.perform(put("/api/runs/{runId}/file", runId)
                        .param("path", "README.md")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(editBody))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/gates/{gateId}/changes", gate.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.gate_status").value("takeover_in_progress"))
                .andExpect(jsonPath("$.data.git_changes[0].path").value("README.md"))
                .andExpect(jsonPath("$.data.git_changes[0].status").value("modified"))
                .andExpect(jsonPath("$.data.git_summary.files_changed").value(1));
    }

    @Test
    void gateChangesShowsCurrentRunScopeFilesDuringLocalTakeover() throws Exception {
        var flow = createPublishedFlow("ctrl-local-takeover-run-scope-flow", approvalFlowYaml("ctrl-local-takeover-run-scope-flow"), "implement-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Review local takeover run artifacts");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        String startBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", gate.getResourceVersion(),
                "comment", "Take over locally",
                "takeover_mode", "local"
        ));

        mockMvc.perform(post("/api/gates/{gateId}/takeover/start", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(startBody))
                .andExpect(status().isOk());

        Path report = Path.of(run.getWorkspaceRoot()).resolve(".hgsdlc/nodes/" + gate.getNodeId()
                + "/attempt-1/report.md");
        Files.createDirectories(report.getParent());
        Files.writeString(report, "edited during takeover\n");

        mockMvc.perform(get("/api/gates/{gateId}/changes", gate.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.gate_status").value("takeover_in_progress"))
                .andExpect(jsonPath("$.data.run_scope_changes[0].path").value(
                        "nodes/" + gate.getNodeId() + "/attempt-1/report.md"))
                .andExpect(jsonPath("$.data.run_scope_changes[0].status").value("present"));
    }

    @Test
    void gateDiffShowsRemoteHumanDiffDuringTakeover() throws Exception {
        var flow = createPublishedFlow("ctrl-takeover-diff-flow", approvalFlowYaml("ctrl-takeover-diff-flow"), "implement-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Review human takeover diff");
        RunEntity run = waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        String startBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", gate.getResourceVersion(),
                "comment", "Take over locally",
                "takeover_mode", "ide"
        ));

        mockMvc.perform(post("/api/gates/{gateId}/takeover/start", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(startBody))
                .andExpect(status().isOk());

        pushHumanTakeoverCommit(run.getWorkBranch(), "controller takeover diff");

        mockMvc.perform(get("/api/gates/{gateId}/diff", gate.getId())
                        .param("path", "README.md")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.path").value("README.md"))
                .andExpect(jsonPath("$.data.patch").value(containsString("controller takeover diff")))
                .andExpect(jsonPath("$.data.modified_content").value(containsString("controller takeover diff")));
    }

    @Test
    void gateDiffShowsLocalWorkspaceDiffDuringLocalTakeover() throws Exception {
        var flow = createPublishedFlow("ctrl-local-takeover-diff-flow", approvalFlowYaml("ctrl-local-takeover-diff-flow"), "implement-change");

        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Review local takeover diff");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.WAITING_GATE);
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        String startBody = objectMapper.writeValueAsString(Map.of(
                "expected_gate_version", gate.getResourceVersion(),
                "comment", "Take over locally",
                "takeover_mode", "local"
        ));

        mockMvc.perform(post("/api/gates/{gateId}/takeover/start", gate.getId())
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(startBody))
                .andExpect(status().isOk());

        MvcResult read = mockMvc.perform(get("/api/runs/{runId}/file", runId)
                        .param("path", "README.md")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        String baseHash = objectMapper.readTree(read.getResponse().getContentAsString())
                .path("data").path("hash").asText();

        String editBody = objectMapper.writeValueAsString(Map.of(
                "content", "seed\nctrl test\ncontroller local takeover diff\n",
                "base_hash", baseHash
        ));
        mockMvc.perform(put("/api/runs/{runId}/file", runId)
                        .param("path", "README.md")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(editBody))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/gates/{gateId}/diff", gate.getId())
                        .param("path", "README.md")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.path").value("README.md"))
                .andExpect(jsonPath("$.data.patch").value(containsString("controller local takeover diff")))
                .andExpect(jsonPath("$.data.modified_content").value(containsString("controller local takeover diff")));
    }

    @Test
    void giveUpEndpointIsNotExposed() throws Exception {
        mockMvc.perform(post("/api/runs/{runId}/give-up", UUID.randomUUID())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
    }

    @Test
    void getRunListReturnsPaginatedRuns() throws Exception {
        var flow = createPublishedFlow("ctrl-list-flow", terminalOnlyFlowYaml("ctrl-list-flow"), "complete");
        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "List test");
        waitForRunStatus(runId, Duration.ofSeconds(10), RunStatus.COMPLETED);

        mockMvc.perform(get("/api/runs")
                        .param("limit", "10")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray())
                .andExpect(jsonPath("$.data[0].run_id").isString())
                .andExpect(jsonPath("$.data[0].status").isString());
    }

    @Test
    void gateInboxListsOpenGatesForCurrentUser() throws Exception {
        var flow = createPublishedFlow("ctrl-inbox-flow", approvalFlowYaml("ctrl-inbox-flow"), "implement-change");
        UUID runId = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Inbox test");
        GateInstanceEntity gate = waitForGateStatus(runId, Duration.ofSeconds(10), GateStatus.AWAITING_ASSIGNEE_DECISION);

        mockMvc.perform(get("/api/gates/inbox")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray())
                .andExpect(jsonPath("$.data[0].gate_id").value(gate.getId().toString()));
    }

    @Test
    void purgeRunsPreviewAndDeleteRemovesOlderRunReferences() throws Exception {
        Instant cutoff = Instant.parse("2026-05-15T00:00:00Z");
        RunScheduleEntity schedule = RunScheduleEntity.builder()
                .id(UUID.randomUUID())
                .projectId(project.getId())
                .flowCanonicalName("flow@test")
                .targetBranch("main")
                .featureRequest("Schedule cleanup")
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .publishMode(RunPublishMode.LOCAL)
                .gateMode(RunGateMode.REQUIRE_ALL_GATES)
                .cronExpr("0 0 * * * *")
                .timezone("UTC")
                .overlapStrategy(RunScheduleOverlapStrategy.SKIP)
                .status(RunScheduleStatus.ACTIVE)
                .queueOnePending(false)
                .createdBy("tester")
                .createdAt(Instant.parse("2026-04-01T00:00:00Z"))
                .updatedAt(Instant.parse("2026-04-01T00:00:00Z"))
                .build();
        runScheduleJpaRepository.save(schedule);

        RunEntity oldRun = persistRun("ctrl-purge-old", Instant.parse("2026-04-10T00:00:00Z"));
        RunEntity freshRun = persistRun("ctrl-purge-fresh", Instant.parse("2026-05-20T00:00:00Z"));
        Path oldWorkspace = Path.of(oldRun.getWorkspaceRoot());
        Files.createDirectories(oldWorkspace);
        Files.writeString(oldWorkspace.resolve("note.txt"), "old");
        Files.createDirectories(oldWorkspace.resolve(".hgsdlc/logs"));
        Files.writeString(oldWorkspace.resolve(".hgsdlc/logs/agent.log"), "platform-log");

        project.setLastRunId(oldRun.getId());
        projectRepository.save(project);

        schedule.setLastRunId(oldRun.getId());
        schedule.setLastRunStatus("completed");
        runScheduleJpaRepository.save(schedule);

        String previewBody = objectMapper.writeValueAsString(Map.of(
                "delete_before", cutoff.toString(),
                "dry_run", true
        ));

        mockMvc.perform(post("/api/runs/purge")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(previewBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.candidate_run_count").value(1))
                .andExpect(jsonPath("$.data.workspace_directory_count").value(1));

        String deleteBody = objectMapper.writeValueAsString(Map.of(
                "delete_before", cutoff.toString(),
                "dry_run", false
        ));

        mockMvc.perform(post("/api/runs/purge")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(deleteBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.candidate_run_count").value(1));

        Assertions.assertTrue(runRepository.findById(oldRun.getId()).isEmpty());
        Assertions.assertTrue(runRepository.findById(freshRun.getId()).isPresent());
        Assertions.assertNull(projectRepository.findById(project.getId()).orElseThrow().getLastRunId());
        RunScheduleEntity persistedSchedule = runScheduleJpaRepository.findById(schedule.getId()).orElseThrow();
        Assertions.assertNull(persistedSchedule.getLastRunId());
        Assertions.assertNull(persistedSchedule.getLastRunStatus());
        Assertions.assertFalse(Files.exists(oldWorkspace));

        mockMvc.perform(get("/api/runs/{runId}", oldRun.getId())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
    }

    @Test
    void purgeRunsReturns403ForTeamUser() throws Exception {
        var team = createTeam("purge-team");
        String teamToken = teamUserToken(team.getId(), TeamRole.TEAM_MEMBER);

        String body = objectMapper.writeValueAsString(Map.of(
                "delete_before", Instant.now().minusSeconds(60).toString(),
                "dry_run", true
        ));

        mockMvc.perform(post("/api/runs/purge")
                        .header("Authorization", "Bearer " + teamToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isForbidden());
    }

    @Test
    void workspaceCleanupStatusReturnsLogAndDiskForOperator() throws Exception {
        RunEntity cleanedRun = persistRun("ctrl-cleanup-status", Instant.now().minus(Duration.ofDays(4)));
        Files.createDirectories(tempDir.resolve("workspace"));
        cleanupLogJpaRepository.save(RunWorkspaceCleanupLogEntity.builder()
                .id(UUID.randomUUID())
                .cleanedAt(Instant.now().minusSeconds(60))
                .runId(cleanedRun.getId())
                .runStatus(RunStatus.COMPLETED)
                .sizeBytes(256L)
                .reason(WorkspaceCleanupReason.AGE)
                .triggeredBy("test")
                .build());

        mockMvc.perform(get("/api/runtime/workspace-cleanup")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.log.length()").value(1))
                .andExpect(jsonPath("$.data.log[0].run_id").value(cleanedRun.getId().toString()))
                .andExpect(jsonPath("$.data.log[0].run_status").value("completed"))
                .andExpect(jsonPath("$.data.log[0].size_bytes").value(256))
                .andExpect(jsonPath("$.data.log[0].reason").value("age"))
                .andExpect(jsonPath("$.data.log[0].cleaned_at").isString())
                .andExpect(jsonPath("$.data.log[0].triggered_by").value("test"))
                .andExpect(jsonPath("$.data.disk.free_bytes").isNumber())
                .andExpect(jsonPath("$.data.disk.total_bytes").isNumber());
    }

    @Test
    void workspaceCleanupStatusReturnsGlobalLogAndDiskForTeamUser() throws Exception {
        var team = createTeam("cleanup-team");
        String teamToken = teamUserToken(team.getId(), TeamRole.TEAM_MEMBER);
        RunEntity otherTeamRun = persistRun("other-team-cleanup", Instant.now().minus(Duration.ofDays(4)));
        cleanupLogJpaRepository.save(RunWorkspaceCleanupLogEntity.builder()
                .id(UUID.randomUUID())
                .cleanedAt(Instant.now().minusSeconds(60))
                .runId(otherTeamRun.getId())
                .runStatus(RunStatus.COMPLETED)
                .sizeBytes(256L)
                .reason(WorkspaceCleanupReason.AGE)
                .triggeredBy("system")
                .build());

        mockMvc.perform(get("/api/runtime/workspace-cleanup")
                        .header("Authorization", "Bearer " + teamToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.log[0].run_id").value(otherTeamRun.getId().toString()))
                .andExpect(jsonPath("$.data.disk.free_bytes").isNumber());

    }

    @Test
    void unauthenticatedWorkspaceCleanupStatusReturns401() throws Exception {
        mockMvc.perform(get("/api/runtime/workspace-cleanup"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void serverStateMetricsReturnsWindowSamplesAscByCapturedAt() throws Exception {
        jdbcTemplate.execute("DELETE FROM server_metric_samples");
        // окно в прошлом, чтобы живой сэмплер (real clock) не попадал в выборку
        Instant windowEnd = Instant.now().minus(Duration.ofHours(1)).truncatedTo(ChronoUnit.SECONDS);
        Instant windowStart = windowEnd.minus(Duration.ofMinutes(15));
        serverMetricSampleJpaRepository.save(ServerMetricSampleEntity.builder()
                .id(UUID.randomUUID())
                .capturedAt(windowEnd)
                .cpuPercent(70.5)
                .memUsedBytes(12_000L)
                .memTotalBytes(16_000L)
                .build());
        serverMetricSampleJpaRepository.save(ServerMetricSampleEntity.builder()
                .id(UUID.randomUUID())
                .capturedAt(windowStart)
                .cpuPercent(null)
                .memUsedBytes(8_000L)
                .memTotalBytes(16_000L)
                .build());

        mockMvc.perform(get("/api/runtime/server-state/metrics")
                        .param("from", windowStart.toString())
                        .param("to", windowEnd.toString())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.samples.length()").value(2))
                .andExpect(jsonPath("$.data.samples[0].captured_at").value(windowStart.toString()))
                .andExpect(jsonPath("$.data.samples[0].cpu_percent").value(nullValue()))
                .andExpect(jsonPath("$.data.samples[0].mem_used_bytes").value(8_000))
                .andExpect(jsonPath("$.data.samples[0].mem_total_bytes").value(16_000))
                .andExpect(jsonPath("$.data.samples[1].captured_at").value(windowEnd.toString()))
                .andExpect(jsonPath("$.data.samples[1].cpu_percent").value(70.5))
                .andExpect(jsonPath("$.data.samples[1].mem_used_bytes").value(12_000))
                .andExpect(jsonPath("$.data.samples[1].mem_total_bytes").value(16_000));
    }

    @Test
    void serverStateMetricsCapsResponseToLatestSamples() throws Exception {
        jdbcTemplate.execute("DELETE FROM server_metric_samples");
        Instant windowEnd = Instant.now().minus(Duration.ofHours(1)).truncatedTo(ChronoUnit.SECONDS);
        Instant windowStart = windowEnd.minus(Duration.ofMinutes(90));
        int total = ServerMetricQueryService.MAX_SAMPLES + 3;
        jdbcTemplate.batchUpdate(
                "INSERT INTO server_metric_samples (id, captured_at, cpu_percent, mem_used_bytes, mem_total_bytes) VALUES (?, ?, ?, ?, ?)",
                new BatchPreparedStatementSetter() {
                    @Override
                    public void setValues(PreparedStatement ps, int i) throws SQLException {
                        ps.setObject(1, UUID.randomUUID());
                        ps.setObject(2, OffsetDateTime.ofInstant(windowStart.plusSeconds(i), ZoneOffset.UTC));
                        ps.setObject(3, 50.0);
                        ps.setLong(4, 8_000L);
                        ps.setLong(5, 16_000L);
                    }

                    @Override
                    public int getBatchSize() {
                        return total;
                    }
                });

        mockMvc.perform(get("/api/runtime/server-state/metrics")
                        .param("from", windowStart.toString())
                        .param("to", windowEnd.toString())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.samples.length()").value(ServerMetricQueryService.MAX_SAMPLES))
                .andExpect(jsonPath("$.data.samples[0].captured_at").value(windowStart.plusSeconds(3).toString()))
                .andExpect(jsonPath("$.data.samples[" + (ServerMetricQueryService.MAX_SAMPLES - 1) + "].captured_at")
                        .value(windowStart.plusSeconds(total - 1).toString()));
    }

    @Test
    void serverStateMetricsRejectsInvalidRangesWith400() throws Exception {
        Instant from = Instant.now().minus(Duration.ofHours(2)).truncatedTo(ChronoUnit.SECONDS);

        mockMvc.perform(get("/api/runtime/server-state/metrics")
                        .param("from", from.toString())
                        .param("to", from.toString())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/runtime/server-state/metrics")
                        .param("from", from.plusSeconds(60).toString())
                        .param("to", from.toString())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/runtime/server-state/metrics")
                        .param("from", from.toString())
                        .param("to", from.plus(Duration.ofDays(7)).plusSeconds(1).toString())
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest());
    }

    @Test
    void serverStateMetricsReturnsSamplesForTeamUser() throws Exception {
        var team = createTeam("server-state-team");
        String teamToken = teamUserToken(team.getId(), TeamRole.TEAM_MEMBER);
        Instant from = Instant.now().minus(Duration.ofHours(2)).truncatedTo(ChronoUnit.SECONDS);

        mockMvc.perform(get("/api/runtime/server-state/metrics")
                        .param("from", from.toString())
                        .param("to", from.plus(Duration.ofMinutes(15)).toString())
                        .header("Authorization", "Bearer " + teamToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.samples").isArray());
    }

    @Test
    void unauthenticatedServerStateMetricsReturns401() throws Exception {
        Instant from = Instant.now().minus(Duration.ofHours(2)).truncatedTo(ChronoUnit.SECONDS);

        mockMvc.perform(get("/api/runtime/server-state/metrics")
                        .param("from", from.toString())
                        .param("to", from.plus(Duration.ofMinutes(15)).toString()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void manualWorkspaceCleanupEndpointIsRemoved() throws Exception {
        mockMvc.perform(post("/api/runtime/workspace-cleanup/run")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isNotFound());
    }

    @Test
    void workspaceCleanupSettingsUpdateWithInvalidValuesReturns400() throws Exception {
        String invalidRetention = objectMapper.writeValueAsString(Map.of(
                "workspace_retention_days_terminal", 0
        ));

        mockMvc.perform(put("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidRetention))
                .andExpect(status().isBadRequest());

        String invalidMinFreeGb = objectMapper.writeValueAsString(Map.of(
                "disk_min_free_gb", -1
        ));

        mockMvc.perform(put("/api/settings/runtime")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidMinFreeGb))
                .andExpect(status().isBadRequest());
    }

    @Test
    void listDebugRunsReturnsOnlyOwnTeamRunsForTeamUser() throws Exception {
        var team = createTeam("debug-team");
        String teamToken = teamUserToken(team.getId(), TeamRole.TEAM_MEMBER);
        Project ownProject = createProject(projectRepoUrl(project), team.getId());

        RunEntity ownDebugRun = persistRun(ownProject, "debug-scope-flow@1.0", Instant.now().minusSeconds(180), RunStatus.COMPLETED, true);
        persistRun(project, "debug-scope-flow@1.0", Instant.now().minusSeconds(60), RunStatus.COMPLETED, true);

        var result = mockMvc.perform(get("/api/runs/debug")
                        .param("canonicalName", "debug-scope-flow@1.0")
                        .param("limit", "10")
                        .header("Authorization", "Bearer " + teamToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andReturn();

        JsonNode runs = parseJson(readBody(result)).path("data");
        assertEquals(ownDebugRun.getId().toString(), runs.get(0).path("run_id").asText());
    }

    private void assertLaunchParamsFullTemplate(UUID runId, UUID hookId, String flowCanonicalName, boolean storedSnapshot) throws Exception {
        ResultActions response = mockMvc.perform(get("/api/runs/{runId}/launch-params", runId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.run_id").value(runId.toString()))
                .andExpect(jsonPath("$.data.project_id").value(project.getId().toString()))
                .andExpect(jsonPath("$.data.flow_canonical_name").value(flowCanonicalName))
                .andExpect(jsonPath("$.data.flow_id").value("ctrl-launch-params-flow"))
                .andExpect(jsonPath("$.data.feature_request").value("Launch params test"))
                .andExpect(jsonPath("$.data.ai_session_mode").value("isolated_attempt_sessions"))
                .andExpect(jsonPath("$.data.publish_mode").value("local"))
                .andExpect(jsonPath("$.data.gate_mode").value("require_po_gates_only"))
                .andExpect(jsonPath("$.data.debug_mode").value(false))
                .andExpect(jsonPath("$.data.env.ticket").value("ABC-1"))
                .andExpect(jsonPath("$.data.repository_aliases[0]").value("api"))
                .andExpect(jsonPath("$.data.repository_aliases", hasSize(1)))
                .andExpect(jsonPath("$.data.flow_repository_alias").value("api"))
                .andExpect(jsonPath("$.data.repository_branch_overrides.api").value("release/api"));
        if (storedSnapshot) {
            response.andExpect(jsonPath("$.data.outbound_hooks[0]").value(hookId.toString()))
                    .andExpect(jsonPath("$.data.outbound_hooks", hasSize(1)))
                    .andExpect(jsonPath("$.data.repository_alias_mapping").exists())
                    .andExpect(jsonPath("$.data.repository_alias_mapping").isEmpty());
        } else {
            response.andExpect(jsonPath("$.data.outbound_hooks").isEmpty())
                    .andExpect(jsonPath("$.data.repository_alias_mapping").doesNotExist());
        }
    }

    private RunEntity persistRun(String flowName, Instant createdAt) {
        return persistRun(project, flowName + "@1.0", createdAt, RunStatus.COMPLETED, false);
    }

    private void bindSnapshotRepository(RunEntity run, String alias, String repoUrl) {
        runRepositoryRepository.saveAll(List.of(RunRepositoryEntity.builder()
                .id(UUID.randomUUID()).runId(run.getId()).alias(alias).repoUrl(repoUrl)
                .targetBranch("main").workBranch("main")
                .createdAt(Instant.now()).updatedAt(Instant.now()).build()));
    }

    private RunEntity persistRun(
            Project targetProject,
            String flowCanonicalName,
            Instant createdAt,
            RunStatus status,
            boolean debugMode
    ) {
        return persistRun(targetProject, flowCanonicalName, createdAt, status, debugMode, "tester");
    }

    private RunEntity persistRun(
            Project targetProject,
            String flowCanonicalName,
            Instant createdAt,
            RunStatus status,
            boolean debugMode,
            String createdBy
    ) {
        UUID runId = UUID.randomUUID();
        Instant finishedAt = switch (status) {
            case COMPLETED, FAILED, CANCELLED, PUBLISH_FAILED -> createdAt.plusSeconds(60);
            default -> null;
        };
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(targetProject.getId())
                .targetBranch("main")
                .flowCanonicalName(flowCanonicalName)
                .flowSnapshotJson("{\"nodes\":[]}")
                .launchSource(RunLaunchSource.RUN_CONSOLE)
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .publishMode(RunPublishMode.LOCAL)
                .workBranch("main")
                .publishStatus(RunPublishStatus.SKIPPED)
                .status(status)
                .currentNodeId("done")
                .featureRequest("Bulk delete test")
                .debugMode(debugMode)
                .workspaceRoot(tempDir.resolve("workspace/runs").resolve(runId.toString()).toString())
                .createdBy(createdBy)
                .createdAt(createdAt)
                .startedAt(createdAt)
                .finishedAt(finishedAt)
                .build();
        return runRepository.save(run);
    }

    private void persistAuditEvent(UUID runId, Instant eventTime, String eventType) {
        auditEventRepository.save(AuditEventEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .eventType(eventType)
                .eventTime(eventTime)
                .actorType(ActorType.SYSTEM)
                .actorId("runtime")
                .payloadJson("{}")
                .build());
    }

    private String teamUserToken(UUID teamId, TeamRole teamRole) throws Exception {
        String username = "team-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        String password = "password123";
        createTeamUser(username, password, teamRole, teamId);
        return login(username, password);
    }

    private String pushHumanTakeoverCommit(String workBranch, String marker) throws Exception {
        Path cloneDir = tempDir.resolve("takeover-" + UUID.randomUUID());
        runCommand(tempDir, "git", "clone", projectRepoUrl(project), cloneDir.toString());
        runCommand(cloneDir, "git", "checkout", "--track", "origin/" + workBranch);
        runCommand(cloneDir, "git", "config", "user.email", "human-takeover@example.com");
        runCommand(cloneDir, "git", "config", "user.name", "Human Takeover");
        Files.writeString(cloneDir.resolve("README.md"), Files.readString(cloneDir.resolve("README.md")) + marker + "\n");
        runCommand(cloneDir, "git", "add", "README.md");
        runCommand(cloneDir, "git", "commit", "-m", "Human takeover update");
        runCommand(cloneDir, "git", "push");
        return runCommand(cloneDir, "git", "rev-parse", "--verify", "HEAD");
    }

    private String pushWorkflowCommit(String branch, String message, Map<String, String> files) throws Exception {
        Path cloneDir = tempDir.resolve("workflow-commit-" + UUID.randomUUID());
        runCommand(tempDir, "git", "clone", projectRepoUrl(project), cloneDir.toString());
        runCommand(cloneDir, "git", "checkout", branch);
        runCommand(cloneDir, "git", "config", "user.email", "workflow-review@example.com");
        runCommand(cloneDir, "git", "config", "user.name", "Workflow Review");
        for (Map.Entry<String, String> file : files.entrySet()) {
            Path path = cloneDir.resolve(file.getKey());
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            Files.writeString(path, file.getValue());
        }
        runCommand(cloneDir, "git", "add", ".");
        runCommand(cloneDir, "git", "commit", "-m", message);
        runCommand(cloneDir, "git", "push", "origin", branch);
        return runCommand(cloneDir, "git", "rev-parse", "--verify", "HEAD");
    }

    private void returnTakeoverToGate(
            UUID gateId,
            long expectedGateVersion,
            String expectedRemoteHeadSha,
            String comment
    ) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("expected_gate_version", expectedGateVersion);
        body.put("comment", comment);
        if (expectedRemoteHeadSha != null) {
            body.put("expected_remote_head_sha", expectedRemoteHeadSha);
        }
        body.put("completion_mode", "return_to_gate");
        mockMvc.perform(post("/api/gates/{gateId}/takeover/continue", gateId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("awaiting_assignee_decision"))
                .andExpect(jsonPath("$.data.next_run_status").value("waiting_gate"))
                .andExpect(jsonPath("$.data.transition").value(nullValue()))
                .andExpect(jsonPath("$.data.completion_mode").value("return_to_gate"));
    }

    private String runCommand(Path workingDir, String... command) throws Exception {
        Process process = new ProcessBuilder(command)
                .directory(workingDir.toFile())
                .redirectErrorStream(true)
                .start();
        String output = new String(process.getInputStream().readAllBytes());
        int exitCode = process.waitFor();
        if (exitCode != 0) {
            throw new IllegalStateException("Command failed: " + String.join(" ", command) + "\n" + output);
        }
        return output.trim();
    }

    private String terminalOnlyFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Terminal Flow
                description: Controller test terminal flow
                status: published
                start_node_id: complete
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    private MvcResult approveGateRequest(UUID gateId, String requestJson) {
        try {
            return mockMvc.perform(post("/api/gates/{gateId}/approve", gateId)
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestJson))
                    .andReturn();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private MvcResult reworkGateRequest(UUID gateId, String requestJson) {
        try {
            return mockMvc.perform(post("/api/gates/{gateId}/request-rework", gateId)
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(requestJson))
                    .andReturn();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private MvcResult startTakeoverRequest(UUID gateId, long expectedGateVersion) {
        try {
            return mockMvc.perform(post("/api/gates/{gateId}/takeover/start", gateId)
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "expected_gate_version", expectedGateVersion,
                                    "comment", "Start takeover",
                                    "takeover_mode", "local"
                            ))))
                    .andReturn();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private String approvalRequestJson(GateInstanceEntity gate, String comment) {
        try {
            return objectMapper.writeValueAsString(Map.of(
                    "expected_gate_version", gate.getResourceVersion(),
                    "comment", comment
            ));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private String reworkRequestJson(GateInstanceEntity gate, String comment) {
        try {
            return objectMapper.writeValueAsString(Map.of(
                    "expected_gate_version", gate.getResourceVersion(),
                    "comment", comment,
                    "instruction", "Implement requested changes",
                    "keep_changes", true,
                    "session_policy", "new_session",
                    "reviewed_artifact_version_ids", List.of()
            ));
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private boolean waitUntilDone(CompletableFuture<?> future, long timeout, TimeUnit unit) {
        try {
            future.get(timeout, unit);
            return true;
        } catch (TimeoutException ex) {
            return false;
        } catch (Exception ex) {
            return true;
        }
    }

    private String approvalFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Approval Flow
                description: Controller test approval flow
                status: published
                start_node_id: implement-change
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: implement-change
                    title: Implement Change
                    type: command
                    checkpoint_before_run: true
                    execution_context: []
                    instruction: |
                      echo "ctrl test" >> main/README.md
                    produced_artifacts: []
                    expected_mutations:
                      - scope: project
                        path: README.md
                        required: true
                    on_success:
                      transition: review-change
                    on_failure:
                      transition: complete

                  - id: review-change
                    title: Review
                    type: human_approval
                    execution_context: []
                    instruction: |
                      Review changes.
                    produced_artifacts: []
                    expected_mutations: []
                    on_approve:
                      transition: complete
                    on_rework:
                      transition: implement-change
                    assignee: TEAM_MEMBER

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    private String humanInputFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Human Input Flow
                description: Controller test human input flow
                status: published
                start_node_id: draft-questions
                failure_node_id: complete
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: draft-questions
                    title: Draft Questions
                    type: command
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      echo "prepare questions"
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
                """.formatted(flowId, flowId);
    }

    private String cumulativeTakeoverReviewFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Cumulative Takeover Review Flow
                description: Controller workflow regression for cumulative takeover review
                status: published
                start_node_id: implement-change
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: implement-change
                    title: AI changes file1 and file2
                    type: command
                    checkpoint_before_run: true
                    execution_context: []
                    instruction: |
                      printf 'AI file1 B\\n' > main/file1.txt
                      printf 'AI file2 B\\n' > main/file2.txt
                    produced_artifacts: []
                    expected_mutations:
                      - scope: project
                        path: file1.txt
                        required: true
                      - scope: project
                        path: file2.txt
                        required: true
                    on_success:
                      transition: review-change
                    on_failure:
                      transition: complete

                  - id: review-change
                    title: Review cumulative changes
                    type: human_approval
                    execution_context: []
                    instruction: |
                      Review cumulative changes.
                    produced_artifacts: []
                    expected_mutations: []
                    on_approve:
                      transition: complete
                    on_rework:
                      transition: implement-change
                    assignee: TEAM_MEMBER

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    private String aiEnvFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: AI Env Flow
                description: Controller test AI env flow
                status: published
                start_node_id: ai-step
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: ai-step
                    title: AI Step
                    type: ai
                    routing_type: static
                    execution_context: []
                    instruction: |
                      Use ticket ${env.ticket} and team ${env["team"]}.
                    skill_refs: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: complete

                  - id: complete
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }

    private String aiAgentFailureFlowYaml(String flowId) {
        return """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: AI Agent Failure Flow
                description: AI node fails with agent execution error
                status: published
                start_node_id: ai-start
                failure_node_id: terminal-fail
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: ai-start
                    title: AI Start
                    type: ai
                    routing_type: static
                    checkpoint_before_run: false
                    execution_context: []
                    instruction: |
                      [[FAIL]] force agent failure
                    skill_refs: []
                    produced_artifacts: []
                    expected_mutations: []
                    on_success:
                      transition: terminal
                    on_failure:
                      transition: terminal-fail

                  - id: terminal
                    title: Terminal
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []

                  - id: terminal-fail
                    title: Terminal Failure
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId);
    }
}
