package ru.hgd.sdlc.runtime.application;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import ru.hgd.sdlc.adapters.rest.ApiError;
import ru.hgd.sdlc.adapters.rest.GlobalExceptionHandler;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.command.CompleteTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.StartTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.TakeoverCompletionMode;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.GateActionResult;
import ru.hgd.sdlc.application.execution.result.RunScopeChangeEntry;
import ru.hgd.sdlc.application.execution.service.HumanTakeoverService;
import ru.hgd.sdlc.application.execution.service.InstructionTemplateRenderer;
import ru.hgd.sdlc.application.execution.service.StepContextResolver;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.GateApproveCommitService;
import ru.hgd.sdlc.application.execution.support.GateCommitIdentityResolver;
import ru.hgd.sdlc.application.execution.support.GateStepSummaryBuilder;
import ru.hgd.sdlc.application.execution.support.GateTransitionService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunScopeSnapshotService;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.project.ProjectPublicationTemplateService;
import ru.hgd.sdlc.application.project.result.ProjectPublicationTemplatesResult;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

class HumanTakeoverServiceTest {
    private static final UUID PROJECT_ID = UUID.fromString("0f6c7f2a-1b4d-4a6e-9c0f-3c7a51d2e8b1");


    private ExecutionRunRepository runRepository;
    private ExecutionGateInstanceRepository gateRepository;
    private ExecutionNodeExecutionRepository nodeExecutionRepository;
    private GateDecisionPolicyService gateDecisionPolicyService;
    private RunBranchSyncService runBranchSyncService;
    private ProjectPublicationTemplateService templateService;
    private RunStateTxService runStateTxService;
    private GateApproveCommitService gateApproveCommitService;
    private GateCommitIdentityResolver gateCommitIdentityResolver;
    private GateStepSummaryBuilder gateStepSummaryBuilder;
    private GateTransitionService gateTransitionService;
    private AuditTxService auditTxService;
    private RunRepositoryWorkspaceService runRepositoryWorkspaceService;
    private RunScopeSnapshotService runScopeSnapshotService;
    private IdentityPort identityPort;
    private ClockPort clockPort;
    private HumanTakeoverService service;

    @BeforeEach
    void setUp() {
        runRepository = Mockito.mock(ExecutionRunRepository.class);
        gateRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        gateDecisionPolicyService = Mockito.mock(GateDecisionPolicyService.class);
        runBranchSyncService = Mockito.mock(RunBranchSyncService.class);
        Mockito.when(runBranchSyncService.hasUncommittedChanges(
                Mockito.any(RunEntity.class), Mockito.any(RunRepositoryWorkspace.class)))
                .thenReturn(true);
        templateService = Mockito.mock(ProjectPublicationTemplateService.class);
        Mockito.when(templateService.resolveEffectiveTemplates(PROJECT_ID))
                .thenReturn(new ProjectPublicationTemplatesResult(
                        PROJECT_ID, "commit", "title", "body", "approve", "Takeover test message",
                        false, false, false, false, false));
        runStateTxService = Mockito.mock(RunStateTxService.class);
        Mockito.when(runStateTxService.startHumanTakeover(Mockito.any()))
                .thenAnswer(invocation -> {
                    RunStateTxService.HumanTakeoverStartCommand command = invocation.getArgument(0);
                    return new GateActionResult(
                            GateInstanceEntity.builder()
                                    .id(command.gateId())
                                    .runId(command.runId())
                                    .nodeExecutionId(command.nodeExecutionId())
                                    .gateKind(GateKind.HUMAN_APPROVAL)
                                    .status(GateStatus.TAKEOVER_IN_PROGRESS)
                                    .resourceVersion(command.expectedGateVersion() + 1L)
                                    .build(),
                            RunEntity.builder()
                                    .id(command.runId()).projectId(PROJECT_ID)
                                    .status(RunStatus.HUMAN_TAKEOVER)
                                    .build()
                    );
                });
        gateApproveCommitService = Mockito.mock(GateApproveCommitService.class);
        gateCommitIdentityResolver = Mockito.mock(GateCommitIdentityResolver.class);
        Mockito.when(gateCommitIdentityResolver.resolve(Mockito.eq(PROJECT_ID), Mockito.anyString()))
                .thenAnswer(invocation -> {
                    String login = invocation.getArgument(1);
                    return new GateCommitIdentityResolver.ApprovalIdentity(login, login + "@hgsdlc.com",
                            "runtime", "runtime@example.com",
                            ru.hgd.sdlc.domain.project.GateCommitIdentityMode.PLATFORM_USER);
                });
        gateStepSummaryBuilder = Mockito.mock(GateStepSummaryBuilder.class);
        gateTransitionService = Mockito.mock(GateTransitionService.class);
        auditTxService = Mockito.mock(AuditTxService.class);
        runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        runScopeSnapshotService = Mockito.mock(RunScopeSnapshotService.class);
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(Mockito.any(RunEntity.class)))
                .thenAnswer(invocation -> {
                    RunEntity run = invocation.getArgument(0);
                    return List.of(new RunRepositoryWorkspace(
                            run.getId(),
                            "main",
                            java.nio.file.Path.of("/tmp/run/main"),
                            "https://example.com/main.git",
                            run.getTargetBranch(),
                            run.getWorkBranch(),
                            run.getBaseHeadSha()
                    ));
                });
        identityPort = Mockito.mock(IdentityPort.class);
        clockPort = Mockito.mock(ClockPort.class);
        Mockito.when(gateApproveCommitService.commitApproveRepositories(
                Mockito.any(RunEntity.class),
                Mockito.any(GateInstanceEntity.class),
                Mockito.any(),
                Mockito.any(),
                Mockito.any()
        )).thenReturn(List.of(new GateApproveCommitService.RepositoryCommitResult(
                "main", "committed", "approve-commit-sha"
        )));

        service = new HumanTakeoverService(
                runRepository,
                gateRepository,
                nodeExecutionRepository,
                gateDecisionPolicyService,
                runBranchSyncService,
                runStateTxService,
                gateApproveCommitService,
                gateCommitIdentityResolver,
                gateStepSummaryBuilder,
                gateTransitionService,
                auditTxService,
                new JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper()),
                runRepositoryWorkspaceService,
                runScopeSnapshotService,
                identityPort,
                clockPort,
                new RunWorkflowLockService(),
                new ru.hgd.sdlc.application.benchmark.suite.BenchGatePolicyService(null),
                Mockito.mock(ru.hgd.sdlc.application.execution.support.GateReviewPolicyService.class)
        , new ru.hgd.sdlc.application.execution.support.HumanApprovalContract(new ru.hgd.sdlc.application.execution.support.JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper())),
                templateService, new InstructionTemplateRenderer(),
                new StepContextResolver(nodeExecutionRepository, new com.fasterxml.jackson.databind.ObjectMapper()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"local", "ide"})
    void startTakeoverPersistsTakeoverMetadataAndTransitionsRun(String takeoverMode) {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId).projectId(PROJECT_ID)
                .status(RunStatus.WAITING_GATE)
                .workBranch("run/" + runId)
                .flowSnapshotJson("{}")
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .nodeId("review-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_ASSIGNEE_DECISION)
                .payloadJson("{\"comment\":\"ready\"}")
                .resourceVersion(3L)
                .openedAt(Instant.parse("2026-06-27T10:00:00Z"))
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("review-change")
                .nodeKind("human_approval")
                .attemptNo(1)
                .status(NodeExecutionStatus.WAITING_GATE)
                .startedAt(Instant.parse("2026-06-27T09:00:00Z"))
                .build();
        NodeModel node = NodeModel.builder()
                .id("review-change")
                .allowedRoles(List.of(Role.FLOW_CONFIGURATOR.name()))
                .build();
        User user = User.builder()
                .id(UUID.randomUUID())
                .username("flow-configurator")
                .role(Role.FLOW_CONFIGURATOR)
                .roles(Set.of(Role.FLOW_CONFIGURATOR))
                .build();

        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run), Optional.of(run));
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(new RunRepositoryWorkspace(
                runId,
                "main",
                java.nio.file.Path.of("/tmp/run/main"),
                "https://example.com/main.git",
                "main",
                run.getWorkBranch(),
                null
        )));
        Mockito.when(nodeExecutionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        Mockito.when(gateDecisionPolicyService.parseFlowSnapshot(run)).thenReturn(FlowModel.builder().build());
        Mockito.when(gateDecisionPolicyService.requireNode(Mockito.any(), Mockito.eq("review-change"))).thenReturn(node);
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("flow-configurator");
        Mockito.when(clockPort.now()).thenReturn(Instant.parse("2026-06-27T10:15:00Z"));
        String expectedMessage = "Snapshot " + gateId + "/" + runId + " by flow-configurator: Take over";
        Mockito.when(templateService.resolveEffectiveTemplates(PROJECT_ID))
                .thenReturn(new ProjectPublicationTemplatesResult(
                        PROJECT_ID, "commit", "title", "body", "approve",
                        "Snapshot ${gate.id}/${run.id} by ${takeover.username}: ${takeover.comment}",
                        false, false, false, false, false));
        Mockito.when(runBranchSyncService.createHandoffSnapshotCommit(
                        Mockito.eq(run),
                        Mockito.any(RunRepositoryWorkspace.class),
                        Mockito.eq(expectedMessage)))
                .thenReturn("abc123");
        Mockito.when(runBranchSyncService.resolveHead(Mockito.eq(run), Mockito.any(RunRepositoryWorkspace.class)))
                .thenReturn("review-def456", "def456");
        Mockito.when(runScopeSnapshotService.listRunScopeChanges(run)).thenReturn(List.of(
                new RunScopeChangeEntry("nodes/review-change/attempt-1/report.md", "present", 12L, "checksum-before")
        ));
        GateActionResult result = service.startTakeover(gateId, new StartTakeoverCommand(3L, "Take over", takeoverMode), user);

        Assertions.assertEquals(GateStatus.TAKEOVER_IN_PROGRESS, result.gate().getStatus());
        ArgumentCaptor<RunStateTxService.HumanTakeoverStartCommand> commandCaptor =
                ArgumentCaptor.forClass(RunStateTxService.HumanTakeoverStartCommand.class);
        Mockito.verify(runStateTxService).startHumanTakeover(commandCaptor.capture());
        Assertions.assertEquals(runId, commandCaptor.getValue().runId());
        Assertions.assertEquals(gateId, commandCaptor.getValue().gateId());
        Assertions.assertEquals(executionId, commandCaptor.getValue().nodeExecutionId());
        Assertions.assertEquals(3L, commandCaptor.getValue().expectedGateVersion());
        Map<String, Object> payload = commandCaptor.getValue().takeoverPayload();
        Assertions.assertEquals(run.getWorkBranch(), payload.get("takeover_branch"));
        Assertions.assertEquals("def456", payload.get("takeover_base_head_sha"));
        Assertions.assertEquals("origin", payload.get("takeover_remote_name"));
        Assertions.assertEquals(takeoverMode, payload.get("takeover_mode"));
        Assertions.assertEquals("flow-configurator", payload.get("takeover_started_by"));
        Assertions.assertEquals("abc123", payload.get("takeover_snapshot_commit_sha"));
        Assertions.assertDoesNotThrow(() -> UUID.fromString((String) payload.get("takeover_session_id")));
        Assertions.assertEquals("review-def456", payload.get("review_base_head_sha"));
        @SuppressWarnings("unchecked")
        Map<String, String> reviewBaseHeadShas = (Map<String, String>) payload.get("review_base_head_shas");
        Assertions.assertEquals(Map.of("main", "review-def456"), reviewBaseHeadShas);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> baseline = (List<Map<String, Object>>) payload.get("takeover_run_scope_baseline");
        Assertions.assertEquals(1, baseline.size());
        Assertions.assertEquals("nodes/review-change/attempt-1/report.md", baseline.getFirst().get("path"));
        Assertions.assertEquals("checksum-before", baseline.getFirst().get("checksum"));
        if ("ide".equals(takeoverMode)) {
            Mockito.verify(runBranchSyncService).pushWorkBranch(
                    Mockito.eq(run), Mockito.any(RunRepositoryWorkspace.class), Mockito.eq("origin"));
            org.mockito.InOrder gitOrder = Mockito.inOrder(runBranchSyncService);
            gitOrder.verify(runBranchSyncService).createHandoffSnapshotCommit(
                    Mockito.eq(run), Mockito.any(RunRepositoryWorkspace.class), Mockito.eq(expectedMessage));
            gitOrder.verify(runBranchSyncService).pushWorkBranch(
                    Mockito.eq(run), Mockito.any(RunRepositoryWorkspace.class), Mockito.eq("origin"));
        } else {
            Mockito.verify(runBranchSyncService, Mockito.never()).pushWorkBranch(
                    Mockito.eq(run), Mockito.any(RunRepositoryWorkspace.class), Mockito.anyString());
        }
        Mockito.verify(templateService).resolveEffectiveTemplates(PROJECT_ID);
        Mockito.verify(auditTxService, Mockito.never()).appendAudit(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()
        );
    }

    @Test
    void cleanRepositorySkipsTemplateRenderingAndSnapshotCommit() {
        StartFixture fixture = prepareStartFixture();
        Mockito.when(runBranchSyncService.hasUncommittedChanges(fixture.run(), fixture.repository()))
                .thenReturn(false);

        service.startTakeover(fixture.gate().getId(), new StartTakeoverCommand(3L, null, "local"), fixture.user());

        Mockito.verifyNoInteractions(templateService);
        Mockito.verify(runBranchSyncService, Mockito.times(1))
                .hasUncommittedChanges(fixture.run(), fixture.repository());
        Mockito.verify(runBranchSyncService, Mockito.never())
                .createHandoffSnapshotCommit(Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(runStateTxService).startHumanTakeover(Mockito.any());
    }

    @Test
    void snapshotTemplateSeesTheSameRootsAsTheApprovalTemplate() {
        StartFixture fixture = prepareStartFixture();
        fixture.run().setFlowCanonicalName("review-flow");
        fixture.run().setEnvironmentJson("{\"RELEASE_LABEL\":\"rc1\"}");
        Mockito.when(templateService.resolveEffectiveTemplates(PROJECT_ID))
                .thenReturn(new ProjectPublicationTemplatesResult(
                        PROJECT_ID, "commit", "title", "body", "approve",
                        "takeover(${gate.node_id}/${gate.kind}): ${run.flow} ${run.work_branch} "
                                + "${env.RELEASE_LABEL} by ${takeover.username}: ${comment}",
                        false, false, false, false, false));

        service.startTakeover(
                fixture.gate().getId(), new StartTakeoverCommand(3L, "Take over", "local"), fixture.user());

        Mockito.verify(runBranchSyncService).createHandoffSnapshotCommit(
                fixture.run(),
                fixture.repository(),
                "takeover(review-change/human_approval): review-flow " + fixture.run().getWorkBranch()
                        + " rc1 by reviewer: Take over"
        );
    }

    @Test
    void invalidSnapshotTemplateStopsTakeoverBeforeCommitOrPush() {
        StartFixture fixture = prepareStartFixture();
        Mockito.when(templateService.resolveEffectiveTemplates(PROJECT_ID))
                .thenReturn(new ProjectPublicationTemplatesResult(
                        PROJECT_ID, "commit", "title", "body", "approve", "${missing.value}",
                        false, false, false, false, false));

        Assertions.assertThrows(ValidationException.class, () -> service.startTakeover(
                fixture.gate().getId(), new StartTakeoverCommand(3L, "Take over", "ide"), fixture.user()));

        Mockito.verify(runBranchSyncService, Mockito.never()).createHandoffSnapshotCommit(
                Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(runBranchSyncService, Mockito.never()).pushWorkBranch(
                Mockito.any(), Mockito.any(), Mockito.anyString());
        Mockito.verifyNoInteractions(runStateTxService);
        Assertions.assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, fixture.gate().getStatus());
        Assertions.assertEquals(RunStatus.WAITING_GATE, fixture.run().getStatus());
    }

    private StartFixture prepareStartFixture() {
        UUID runId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).projectId(PROJECT_ID).status(RunStatus.WAITING_GATE)
                .workBranch("run/" + runId).flowSnapshotJson("{}").build();
        GateInstanceEntity gate = GateInstanceEntity.builder().id(UUID.randomUUID()).runId(runId)
                .nodeExecutionId(executionId).nodeId("review-change")
                .gateKind(GateKind.HUMAN_APPROVAL).status(GateStatus.AWAITING_ASSIGNEE_DECISION)
                .payloadJson("{}").resourceVersion(3L).build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder().id(executionId).runId(runId)
                .nodeId("review-change").nodeKind("human_approval")
                .attemptNo(1).status(NodeExecutionStatus.WAITING_GATE).build();
        User user = User.builder().id(UUID.randomUUID()).username("reviewer")
                .role(Role.FLOW_CONFIGURATOR).roles(Set.of(Role.FLOW_CONFIGURATOR)).build();
        RunRepositoryWorkspace repository = new RunRepositoryWorkspace(
                runId, "main", java.nio.file.Path.of("/tmp/run/main"),
                "https://example.com/main.git", "main", run.getWorkBranch(), null);
        Mockito.when(gateRepository.findById(gate.getId())).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(nodeExecutionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        Mockito.when(gateDecisionPolicyService.parseFlowSnapshot(run)).thenReturn(FlowModel.builder().build());
        Mockito.when(gateDecisionPolicyService.requireNode(Mockito.any(), Mockito.eq("review-change")))
                .thenReturn(NodeModel.builder().id("review-change")
                        .allowedRoles(List.of(Role.FLOW_CONFIGURATOR.name())).build());
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(repository));
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("reviewer");
        Mockito.when(clockPort.now()).thenReturn(Instant.parse("2026-06-27T10:15:00Z"));
        Mockito.when(runBranchSyncService.resolveHead(run, repository)).thenReturn("before", "after");
        return new StartFixture(run, gate, repository, user);
    }

    private record StartFixture(
            RunEntity run, GateInstanceEntity gate, RunRepositoryWorkspace repository, User user
    ) {
    }

    @Test
    void concurrentStartsAreSerializedBeforeDecisionContextAndGit() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId).projectId(PROJECT_ID)
                .status(RunStatus.WAITING_GATE)
                .currentNodeId("review-change")
                .workBranch("run/" + runId)
                .flowSnapshotJson("{}")
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .nodeId("review-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_ASSIGNEE_DECISION)
                .payloadJson("{}")
                .resourceVersion(3L)
                .openedAt(Instant.parse("2026-06-27T10:00:00Z"))
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("review-change")
                .nodeKind("human_approval")
                .attemptNo(1)
                .status(NodeExecutionStatus.WAITING_GATE)
                .startedAt(Instant.parse("2026-06-27T09:00:00Z"))
                .build();
        NodeModel node = NodeModel.builder().id("review-change").build();
        User user = User.builder().id(UUID.randomUUID()).username("reviewer").build();
        RunRepositoryWorkspace repository = new RunRepositoryWorkspace(
                runId,
                "main",
                java.nio.file.Path.of("/tmp/run/main"),
                "https://example.com/main.git",
                "main",
                run.getWorkBranch(),
                null
        );
        CountDownLatch firstAtGit = new CountDownLatch(1);
        CountDownLatch releaseFirstGit = new CountDownLatch(1);
        CountDownLatch secondAtGit = new CountDownLatch(1);
        AtomicInteger gitCalls = new AtomicInteger();

        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(nodeExecutionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        Mockito.when(gateDecisionPolicyService.parseFlowSnapshot(run)).thenReturn(FlowModel.builder().build());
        Mockito.when(gateDecisionPolicyService.requireNode(Mockito.any(), Mockito.eq("review-change"))).thenReturn(node);
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(repository));
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("reviewer");
        Mockito.when(clockPort.now()).thenReturn(Instant.parse("2026-06-27T10:15:00Z"));
        Mockito.when(runBranchSyncService.resolveHead(run, repository)).thenReturn("base", "head");
        Mockito.when(runScopeSnapshotService.listRunScopeChanges(run)).thenReturn(List.of());
        Mockito.when(runBranchSyncService.createHandoffSnapshotCommit(
                        run, repository, "Takeover test message"
                ))
                .thenAnswer(invocation -> {
                    int call = gitCalls.incrementAndGet();
                    if (call == 1) {
                        firstAtGit.countDown();
                        Assertions.assertTrue(releaseFirstGit.await(10, TimeUnit.SECONDS));
                    } else {
                        secondAtGit.countDown();
                    }
                    return "snapshot";
                });
        Mockito.doAnswer(invocation -> {
                    run.setStatus(RunStatus.HUMAN_TAKEOVER);
                    gate.setStatus(GateStatus.TAKEOVER_IN_PROGRESS);
                    return new GateActionResult(gate, run);
                })
                .when(runStateTxService).startHumanTakeover(Mockito.any());

        CompletableFuture<GateActionResult> first = CompletableFuture.supplyAsync(
                () -> service.startTakeover(gateId, new StartTakeoverCommand(3L, "Take over", "local"), user)
        );
        Assertions.assertTrue(firstAtGit.await(10, TimeUnit.SECONDS));
        CompletableFuture<GateActionResult> second = CompletableFuture.supplyAsync(
                () -> service.startTakeover(gateId, new StartTakeoverCommand(3L, "Take over", "local"), user)
        );

        boolean secondReachedGitWhileFirstHeld = secondAtGit.await(250, TimeUnit.MILLISECONDS);
        releaseFirstGit.countDown();
        first.get(10, TimeUnit.SECONDS);
        CompletionException loser = Assertions.assertThrows(CompletionException.class, second::join);

        Assertions.assertFalse(secondReachedGitWhileFirstHeld);
        Assertions.assertInstanceOf(ConflictException.class, loser.getCause());
        Mockito.verify(runStateTxService, Mockito.times(1)).startHumanTakeover(Mockito.any());
    }

    @Test
    void repeatedStartTakeoverCreatesFreshSessionWithoutLeakingOptionalPriorSessionFields() {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId).projectId(PROJECT_ID)
                .status(RunStatus.WAITING_GATE)
                .workBranch("run/" + runId)
                .flowSnapshotJson("{}")
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .nodeId("review-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_ASSIGNEE_DECISION)
                .payloadJson("{}")
                .resourceVersion(3L)
                .openedAt(Instant.parse("2026-06-27T10:00:00Z"))
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("review-change")
                .nodeKind("human_approval")
                .attemptNo(1)
                .status(NodeExecutionStatus.WAITING_GATE)
                .startedAt(Instant.parse("2026-06-27T09:00:00Z"))
                .build();
        NodeModel node = NodeModel.builder()
                .id("review-change")
                .allowedRoles(List.of(Role.FLOW_CONFIGURATOR.name()))
                .build();
        User user = User.builder()
                .id(UUID.randomUUID())
                .username("flow-configurator")
                .role(Role.FLOW_CONFIGURATOR)
                .roles(Set.of(Role.FLOW_CONFIGURATOR))
                .build();
        RunRepositoryWorkspace repository = new RunRepositoryWorkspace(
                runId,
                "main",
                java.nio.file.Path.of("/tmp/run/main"),
                "https://example.com/main.git",
                "main",
                run.getWorkBranch(),
                null
        );

        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run), Optional.of(run));
        Mockito.when(nodeExecutionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        Mockito.when(gateDecisionPolicyService.parseFlowSnapshot(run)).thenReturn(FlowModel.builder().build());
        Mockito.when(gateDecisionPolicyService.requireNode(Mockito.any(), Mockito.eq("review-change"))).thenReturn(node);
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("flow-configurator");
        Mockito.when(clockPort.now()).thenReturn(
                Instant.parse("2026-06-27T10:15:00Z"),
                Instant.parse("2026-06-27T10:30:00Z")
        );
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(repository));
        Mockito.when(runBranchSyncService.resolveHead(run, repository))
                .thenReturn(
                        "review-before-first",
                        "takeover-after-first",
                        "review-before-second",
                        "takeover-after-second"
                );
        Mockito.when(runBranchSyncService.createHandoffSnapshotCommit(
                run, repository, "Takeover test message"
        )).thenReturn("first-snapshot", (String) null);
        List<Map<String, Object>> startedPayloads = new java.util.ArrayList<>();
        Mockito.doAnswer(invocation -> {
                    RunStateTxService.HumanTakeoverStartCommand startCommand = invocation.getArgument(0);
                    startedPayloads.add(startCommand.takeoverPayload());
                    return new GateActionResult(
                            GateInstanceEntity.builder()
                                    .id(gateId)
                                    .runId(runId)
                                    .nodeExecutionId(executionId)
                                    .nodeId("review-change")
                                    .gateKind(GateKind.HUMAN_APPROVAL)
                                    .status(GateStatus.TAKEOVER_IN_PROGRESS)
                                    .resourceVersion(startCommand.expectedGateVersion() + 1L)
                                    .openedAt(gate.getOpenedAt())
                                    .build(),
                            RunEntity.builder().id(runId).projectId(PROJECT_ID).status(RunStatus.HUMAN_TAKEOVER).build()
                    );
                })
                .when(runStateTxService).startHumanTakeover(Mockito.any());

        service.startTakeover(gateId, new StartTakeoverCommand(3L, "First takeover", "local"), user);

        Map<String, Object> firstPayload = startedPayloads.getFirst();
        Map<String, Object> completedFirstPayload = new java.util.LinkedHashMap<>(firstPayload);
        completedFirstPayload.put("takeover_started_at", firstPayload.get("takeover_started_at").toString());
        completedFirstPayload.put("takeover_repository_base_head_shas", Map.of("main", "legacy-first-base"));
        completedFirstPayload.put("takeover_completed_by", "first-actor");
        completedFirstPayload.put("takeover_completed_at", "2026-06-27T10:20:00Z");
        completedFirstPayload.put("takeover_completion_mode", "return_to_gate");
        completedFirstPayload.put("takeover_remote_head_sha", "first-remote-head");
        completedFirstPayload.put("takeover_completed_repositories", List.of(Map.of("alias", "main")));
        completedFirstPayload.put("takeover_complete_comment", "first completion");
        gate.setPayloadJson(new JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper()).toJson(completedFirstPayload));
        gate.setResourceVersion(5L);
        gate.setStatus(GateStatus.AWAITING_ASSIGNEE_DECISION);

        service.startTakeover(gateId, new StartTakeoverCommand(5L, "   ", "local"), user);

        Assertions.assertEquals(2, startedPayloads.size());
        Map<String, Object> secondPayload = startedPayloads.get(1);
        String firstSessionId = (String) firstPayload.get("takeover_session_id");
        String secondSessionId = (String) secondPayload.get("takeover_session_id");
        Assertions.assertDoesNotThrow(() -> UUID.fromString(firstSessionId));
        Assertions.assertDoesNotThrow(() -> UUID.fromString(secondSessionId));
        Assertions.assertNotEquals(firstSessionId, secondSessionId);
        @SuppressWarnings("unchecked")
        Map<String, String> reviewBaseHeadShas = (Map<String, String>) secondPayload.get("review_base_head_shas");
        Assertions.assertEquals(Map.of("main", "review-before-first"), reviewBaseHeadShas);
        Assertions.assertEquals("review-before-first", secondPayload.get("review_base_head_sha"));
        Assertions.assertEquals(run.getWorkBranch(), secondPayload.get("takeover_branch"));
        Assertions.assertEquals("takeover-after-second", secondPayload.get("takeover_base_head_sha"));
        Assertions.assertEquals("origin", secondPayload.get("takeover_remote_name"));
        Assertions.assertEquals("local", secondPayload.get("takeover_mode"));
        Assertions.assertEquals("flow-configurator", secondPayload.get("takeover_started_by"));
        Assertions.assertEquals(Instant.parse("2026-06-27T10:30:00Z"), secondPayload.get("takeover_started_at"));
        Assertions.assertFalse(secondPayload.containsKey("takeover_snapshot_commit_sha"));
        Assertions.assertFalse(secondPayload.containsKey("takeover_comment"));
        Assertions.assertFalse(secondPayload.containsKey("takeover_repository_base_head_shas"));
        Assertions.assertFalse(secondPayload.containsKey("takeover_completed_by"));
        Assertions.assertFalse(secondPayload.containsKey("takeover_completed_at"));
        Assertions.assertFalse(secondPayload.containsKey("takeover_completion_mode"));
        Assertions.assertFalse(secondPayload.containsKey("takeover_remote_head_sha"));
        Assertions.assertFalse(secondPayload.containsKey("takeover_completed_repositories"));
        Assertions.assertFalse(secondPayload.containsKey("takeover_complete_comment"));
        Mockito.verify(runBranchSyncService, Mockito.times(4)).resolveHead(run, repository);
        org.mockito.InOrder gitOrder = Mockito.inOrder(runBranchSyncService);
        gitOrder.verify(runBranchSyncService).resolveHead(run, repository);
        gitOrder.verify(runBranchSyncService).createHandoffSnapshotCommit(
                run, repository, "Takeover test message"
        );
        gitOrder.verify(runBranchSyncService).resolveHead(run, repository);
        gitOrder.verify(runBranchSyncService).resolveHead(run, repository);
        gitOrder.verify(runBranchSyncService).createHandoffSnapshotCommit(
                run, repository, "Takeover test message"
        );
        gitOrder.verify(runBranchSyncService).resolveHead(run, repository);
    }

    @Test
    void startTakeoverGitFailurePreservesPriorCompletionMetadataAndRetriesSameVersion() {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId).projectId(PROJECT_ID)
                .status(RunStatus.WAITING_GATE)
                .workBranch("run/" + runId)
                .flowSnapshotJson("{}")
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .nodeId("review-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_ASSIGNEE_DECISION)
                .payloadJson("""
                        {
                          "review_base_head_sha": "original",
                          "review_base_head_shas": {"main": "original"},
                          "takeover_session_id": 99,
                          "takeover": {"origin_approval_phase":"AWAITING_ASSIGNEE_DECISION"},
                          "takeover_branch": "run/previous",
                          "takeover_base_head_sha": "previous-base",
                          "takeover_repository_base_head_shas": {"main": "legacy-base"},
                          "takeover_remote_name": "legacy-origin",
                          "takeover_mode": ["local"],
                          "takeover_started_by": {"username": "previous-actor"},
                          "takeover_started_at": true,
                          "takeover_snapshot_commit_sha": "previous-snapshot",
                          "takeover_comment": "previous start",
                          "takeover_repositories": [{"alias": "main", "base_head_sha": "previous-base"}],
                          "takeover_run_scope_baseline": [{"path": "old.txt"}],
                          "takeover_completed_by": null,
                          "takeover_completed_at": 1720000000,
                          "takeover_completion_mode": {"legacy": "return_to_gate"},
                          "takeover_remote_head_sha": false,
                          "takeover_completed_repositories": "legacy-main",
                          "takeover_complete_comment": ["previous completion"],
                          "unrelated_gate_field": "preserved"
                        }
                        """)
                .resourceVersion(3L)
                .openedAt(Instant.parse("2026-06-27T10:00:00Z"))
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("review-change")
                .nodeKind("human_approval")
                .attemptNo(1)
                .status(NodeExecutionStatus.WAITING_GATE)
                .startedAt(Instant.parse("2026-06-27T09:00:00Z"))
                .build();
        NodeModel node = NodeModel.builder()
                .id("review-change")
                .allowedRoles(List.of(Role.FLOW_CONFIGURATOR.name()))
                .build();
        User user = User.builder()
                .id(UUID.randomUUID())
                .username("flow-configurator")
                .role(Role.FLOW_CONFIGURATOR)
                .roles(Set.of(Role.FLOW_CONFIGURATOR))
                .build();
        RunRepositoryWorkspace repository = new RunRepositoryWorkspace(
                runId,
                "main",
                java.nio.file.Path.of("/tmp/run/main"),
                "https://example.com/main.git",
                "main",
                run.getWorkBranch(),
                null
        );

        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(nodeExecutionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        Mockito.when(gateDecisionPolicyService.parseFlowSnapshot(run)).thenReturn(FlowModel.builder().build());
        Mockito.when(gateDecisionPolicyService.requireNode(Mockito.any(), Mockito.eq("review-change"))).thenReturn(node);
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("flow-configurator");
        Mockito.when(clockPort.now()).thenReturn(Instant.parse("2026-06-27T10:15:00Z"));
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(repository));
        Mockito.when(runBranchSyncService.resolveHead(run, repository))
                .thenReturn("original", "snapshot", "snapshot", "snapshot");
        Mockito.when(runBranchSyncService.createHandoffSnapshotCommit(
                run, repository, "Takeover test message"
        )).thenThrow(new RuntimeException("simulated snapshot failure")).thenReturn("snapshot");
        JsonPayloads payloads = new JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper());
        Assertions.assertThrows(
                RuntimeException.class,
                () -> service.startTakeover(gateId, new StartTakeoverCommand(3L, "Take over", "local"), user)
        );
        Map<String, Object> persistedPayload = payloads.parseMap(gate.getPayloadJson());
        @SuppressWarnings("unchecked")
        Map<String, String> persistedReviewBaseHeadShas =
                (Map<String, String>) persistedPayload.get("review_base_head_shas");
        Assertions.assertEquals("original", persistedReviewBaseHeadShas.get("main"));
        Assertions.assertEquals("original", persistedPayload.get("review_base_head_sha"));
        Assertions.assertEquals("preserved", persistedPayload.get("unrelated_gate_field"));
        Assertions.assertEquals(99, persistedPayload.get("takeover_session_id"));
        Assertions.assertEquals("previous-actor", ((Map<?, ?>) persistedPayload.get("takeover_started_by")).get("username"));
        Assertions.assertEquals(1720000000, persistedPayload.get("takeover_completed_at"));
        Assertions.assertEquals(
                "return_to_gate",
                ((Map<?, ?>) persistedPayload.get("takeover_completion_mode")).get("legacy")
        );
        Assertions.assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, gate.getStatus());
        Assertions.assertEquals(RunStatus.WAITING_GATE, run.getStatus());
        Mockito.verify(runBranchSyncService).createHandoffSnapshotCommit(
                run, repository, "Takeover test message"
        );
        Mockito.verifyNoInteractions(runStateTxService, auditTxService);

        service.startTakeover(gateId, new StartTakeoverCommand(3L, "Take over", "local"), user);

        ArgumentCaptor<RunStateTxService.HumanTakeoverStartCommand> commandCaptor =
                ArgumentCaptor.forClass(RunStateTxService.HumanTakeoverStartCommand.class);
        Mockito.verify(runStateTxService).startHumanTakeover(commandCaptor.capture());
        Map<String, Object> retryPayload = commandCaptor.getValue().takeoverPayload();
        Assertions.assertEquals(3L, commandCaptor.getValue().expectedGateVersion());
        @SuppressWarnings("unchecked")
        Map<String, String> retryReviewBaseHeadShas =
                (Map<String, String>) retryPayload.get("review_base_head_shas");
        Assertions.assertEquals("original", retryReviewBaseHeadShas.get("main"));
        assertNoTakeoverCompletionMetadata(retryPayload);
    }

    @Test
    void startTakeoverUsesRunRepositoryWorkspaces() {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId).projectId(PROJECT_ID)
                .status(RunStatus.WAITING_GATE)
                .workBranch("run/" + runId)
                .flowSnapshotJson("{}")
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .nodeId("review-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_ASSIGNEE_DECISION)
                .payloadJson("{}")
                .resourceVersion(3L)
                .openedAt(Instant.parse("2026-06-27T10:00:00Z"))
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("review-change")
                .nodeKind("human_approval")
                .attemptNo(1)
                .status(NodeExecutionStatus.WAITING_GATE)
                .startedAt(Instant.parse("2026-06-27T09:00:00Z"))
                .build();
        User user = User.builder()
                .id(UUID.randomUUID())
                .username("flow-configurator")
                .role(Role.FLOW_CONFIGURATOR)
                .roles(Set.of(Role.FLOW_CONFIGURATOR))
                .build();
        RunRepositoryWorkspace back = new RunRepositoryWorkspace(
                runId,
                "back",
                java.nio.file.Path.of("/tmp/run/back"),
                "https://example.com/back.git",
                "main",
                run.getWorkBranch(),
                null
        );
        RunRepositoryWorkspace front = new RunRepositoryWorkspace(
                runId,
                "front",
                java.nio.file.Path.of("/tmp/run/front"),
                "https://example.com/front.git",
                "main",
                run.getWorkBranch(),
                null
        );

        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run), Optional.of(run));
        Mockito.when(nodeExecutionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        Mockito.when(gateDecisionPolicyService.parseFlowSnapshot(run)).thenReturn(FlowModel.builder().build());
        Mockito.when(gateDecisionPolicyService.requireNode(Mockito.any(), Mockito.eq("review-change")))
                .thenReturn(NodeModel.builder().id("review-change").allowedRoles(List.of(Role.FLOW_CONFIGURATOR.name())).build());
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("flow-configurator");
        Mockito.when(clockPort.now()).thenReturn(Instant.parse("2026-06-27T10:15:00Z"));
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(back, front));
        Mockito.when(runBranchSyncService.createHandoffSnapshotCommit(run, back, "Takeover test message"))
                .thenReturn("back-snapshot");
        Mockito.when(runBranchSyncService.resolveHead(run, back)).thenReturn("back-review", "back-takeover");
        Mockito.when(runBranchSyncService.resolveHead(run, front)).thenReturn("front-review", "front-takeover");
        service.startTakeover(gateId, new StartTakeoverCommand(3L, "Take over", "local"), user);

        Mockito.verify(runBranchSyncService).ensureOnWorkBranch(run, back);
        Mockito.verify(runBranchSyncService).ensureOnWorkBranch(run, front);
        Mockito.verify(runBranchSyncService).configureLocalGitIdentity(run, back);
        Mockito.verify(runBranchSyncService).configureLocalGitIdentity(run, front);
        Mockito.verify(runBranchSyncService).createHandoffSnapshotCommit(run, back, "Takeover test message");
        Mockito.verify(runBranchSyncService).createHandoffSnapshotCommit(run, front, "Takeover test message");
        // git status выполняется ровно один раз на репозиторий, а шаблон рендерится один раз на старт
        Mockito.verify(runBranchSyncService, Mockito.times(1)).hasUncommittedChanges(run, back);
        Mockito.verify(runBranchSyncService, Mockito.times(1)).hasUncommittedChanges(run, front);
        Mockito.verify(templateService, Mockito.times(1)).resolveEffectiveTemplates(PROJECT_ID);
        ArgumentCaptor<RunStateTxService.HumanTakeoverStartCommand> commandCaptor =
                ArgumentCaptor.forClass(RunStateTxService.HumanTakeoverStartCommand.class);
        Mockito.verify(runStateTxService).startHumanTakeover(commandCaptor.capture());
        Map<String, Object> takeoverPayload = commandCaptor.getValue().takeoverPayload();
        @SuppressWarnings("unchecked")
        Map<String, String> reviewBaseHeadShas =
                (Map<String, String>) takeoverPayload.get("review_base_head_shas");
        Assertions.assertEquals(Map.of("back", "back-review", "front", "front-review"), reviewBaseHeadShas);
        Assertions.assertEquals("back-review", takeoverPayload.get("review_base_head_sha"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> takeoverRepositories =
                (List<Map<String, Object>>) takeoverPayload.get("takeover_repositories");
        Assertions.assertEquals("back-takeover", takeoverRepositories.get(0).get("base_head_sha"));
        Assertions.assertEquals("front-takeover", takeoverRepositories.get(1).get("base_head_sha"));
        org.mockito.InOrder takeoverOrder = Mockito.inOrder(runBranchSyncService, runStateTxService);
        takeoverOrder.verify(runBranchSyncService).ensureOnWorkBranch(run, back);
        takeoverOrder.verify(runBranchSyncService).ensureOnWorkBranch(run, front);
        takeoverOrder.verify(runBranchSyncService).resolveHead(run, back);
        takeoverOrder.verify(runBranchSyncService).resolveHead(run, front);
        takeoverOrder.verify(runBranchSyncService).createHandoffSnapshotCommit(
                run, back, "Takeover test message"
        );
        takeoverOrder.verify(runBranchSyncService).resolveHead(run, back);
        takeoverOrder.verify(runBranchSyncService).createHandoffSnapshotCommit(
                run, front, "Takeover test message"
        );
        takeoverOrder.verify(runBranchSyncService).resolveHead(run, front);
        takeoverOrder.verify(runStateTxService).startHumanTakeover(Mockito.any());
    }

    @Test
    void completeTakeoverRejectsUnchangedRemoteHeadBeforeMutatingState() {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId).projectId(PROJECT_ID)
                .status(RunStatus.HUMAN_TAKEOVER)
                .workBranch("run/" + runId)
                .flowSnapshotJson("{}")
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .nodeId("review-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.TAKEOVER_IN_PROGRESS)
                .payloadJson("{\"takeover\":{\"origin_approval_phase\":\"AWAITING_ASSIGNEE_DECISION\"},\"takeover_branch\":\"run/" + runId + "\",\"takeover_base_head_sha\":\"abc123\",\"takeover_remote_name\":\"origin\"}")
                .resourceVersion(4L)
                .openedAt(Instant.parse("2026-06-27T10:00:00Z"))
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("review-change")
                .nodeKind("human_approval")
                .attemptNo(1)
                .status(NodeExecutionStatus.WAITING_GATE)
                .startedAt(Instant.parse("2026-06-27T09:00:00Z"))
                .build();
        NodeModel node = NodeModel.builder()
                .id("review-change")
                .allowedRoles(List.of(Role.FLOW_CONFIGURATOR.name()))
                .build();
        User user = User.builder()
                .id(UUID.randomUUID())
                .username("flow-configurator")
                .role(Role.FLOW_CONFIGURATOR)
                .roles(Set.of(Role.FLOW_CONFIGURATOR))
                .build();

        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(nodeExecutionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        Mockito.when(gateDecisionPolicyService.parseFlowSnapshot(run)).thenReturn(FlowModel.builder().build());
        Mockito.when(gateDecisionPolicyService.requireNode(Mockito.any(), Mockito.eq("review-change"))).thenReturn(node);
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("flow-configurator");
        Mockito.when(runBranchSyncService.fetchBranch(
                        Mockito.eq(run),
                        Mockito.any(RunRepositoryWorkspace.class),
                        Mockito.eq("origin"),
                        Mockito.eq("run/" + runId)))
                .thenReturn("abc123");
        Mockito.when(runBranchSyncService.isAncestor(
                        Mockito.eq(run),
                        Mockito.any(RunRepositoryWorkspace.class),
                        Mockito.eq("abc123"),
                        Mockito.eq("abc123")))
                .thenReturn(true);

        Assertions.assertThrows(
                ConflictException.class,
                () -> service.completeTakeover(gateId, new CompleteTakeoverCommand(4L, "Continue", null, false, TakeoverCompletionMode.APPROVE_AND_CONTINUE), user)
        );

        Mockito.verify(runStateTxService, Mockito.never()).completeHumanTakeover(Mockito.eq(runId), Mockito.anyBoolean());
    }

    @Test
    void completeTakeoverFailsWhenSelectedRepositoryMetadataIsMissingFromPayload() {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId).projectId(PROJECT_ID)
                .status(RunStatus.HUMAN_TAKEOVER)
                .workBranch("run/" + runId)
                .flowSnapshotJson("{}")
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .nodeId("review-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.TAKEOVER_IN_PROGRESS)
                .payloadJson("""
                        {
                          "takeover": {"origin_approval_phase":"AWAITING_ASSIGNEE_DECISION"},
                          "takeover_branch": "run/%s",
                          "takeover_base_head_sha": "main-base",
                          "takeover_remote_name": "origin",
                          "takeover_repositories": [
                            {"alias": "main", "branch": "run/%s", "remote_name": "origin", "base_head_sha": "main-base"}
                          ]
                        }
                        """.formatted(runId, runId))
                .resourceVersion(4L)
                .openedAt(Instant.parse("2026-06-27T10:00:00Z"))
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("review-change")
                .nodeKind("human_approval")
                .attemptNo(1)
                .status(NodeExecutionStatus.WAITING_GATE)
                .startedAt(Instant.parse("2026-06-27T09:00:00Z"))
                .build();
        NodeModel node = NodeModel.builder()
                .id("review-change")
                .allowedRoles(List.of(Role.FLOW_CONFIGURATOR.name()))
                .build();
        User user = User.builder()
                .id(UUID.randomUUID())
                .username("flow-configurator")
                .role(Role.FLOW_CONFIGURATOR)
                .roles(Set.of(Role.FLOW_CONFIGURATOR))
                .build();
        RunRepositoryWorkspace main = new RunRepositoryWorkspace(
                runId, "main", java.nio.file.Path.of("/tmp/run/main"),
                "https://example.com/main.git", "main", "run/" + runId, "main-base"
        );
        RunRepositoryWorkspace front = new RunRepositoryWorkspace(
                runId, "front", java.nio.file.Path.of("/tmp/run/front"),
                "https://example.com/front.git", "main", "run/" + runId, "front-base"
        );

        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(nodeExecutionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        Mockito.when(gateDecisionPolicyService.parseFlowSnapshot(run)).thenReturn(FlowModel.builder().build());
        Mockito.when(gateDecisionPolicyService.requireNode(Mockito.any(), Mockito.eq("review-change"))).thenReturn(node);
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("flow-configurator");
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(main, front));

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> service.completeTakeover(gateId, new CompleteTakeoverCommand(4L, "Continue", null, false, TakeoverCompletionMode.APPROVE_AND_CONTINUE), user)
        );

        Assertions.assertTrue(ex.getMessage().contains("front"));
        Mockito.verify(runBranchSyncService, Mockito.never()).fetchBranch(
                Mockito.eq(run),
                Mockito.eq(front),
                Mockito.anyString(),
                Mockito.anyString()
        );
    }

    @Test
    void completeTakeoverLocalModeDoesNotFetchRemoteBranch() {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId).projectId(PROJECT_ID)
                .status(RunStatus.HUMAN_TAKEOVER)
                .workBranch("run/" + runId)
                .flowSnapshotJson("{}")
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .nodeId("review-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.TAKEOVER_IN_PROGRESS)
                .payloadJson("{\"takeover\":{\"origin_approval_phase\":\"AWAITING_ASSIGNEE_DECISION\"},\"takeover_branch\":\"run/" + runId + "\",\"takeover_base_head_sha\":\"abc123\",\"takeover_remote_name\":\"origin\",\"takeover_mode\":\"local\"}")
                .resourceVersion(4L)
                .openedAt(Instant.parse("2026-06-27T10:00:00Z"))
                .build();
        GateInstanceEntity completedGate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .nodeId("review-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.APPROVED)
                .resourceVersion(5L)
                .openedAt(gate.getOpenedAt())
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("review-change")
                .nodeKind("human_approval")
                .attemptNo(1)
                .status(NodeExecutionStatus.WAITING_GATE)
                .startedAt(Instant.parse("2026-06-27T09:00:00Z"))
                .build();
        NodeModel node = NodeModel.builder()
                .id("review-change")
                .allowedRoles(List.of(Role.FLOW_CONFIGURATOR.name()))
                .build();
        User user = User.builder()
                .id(UUID.randomUUID())
                .username("flow-configurator")
                .role(Role.FLOW_CONFIGURATOR)
                .roles(Set.of(Role.FLOW_CONFIGURATOR))
                .build();

        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run), Optional.of(run));
        Mockito.when(nodeExecutionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        Mockito.when(gateDecisionPolicyService.parseFlowSnapshot(run)).thenReturn(FlowModel.builder().build());
        Mockito.when(gateDecisionPolicyService.requireNode(Mockito.any(), Mockito.eq("review-change"))).thenReturn(node);
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("flow-configurator");
        Mockito.when(clockPort.now()).thenReturn(Instant.parse("2026-06-27T10:20:00Z"));
        Mockito.when(gateStepSummaryBuilder.buildGateApproveStepSummary(node, execution, "Continue"))
                .thenReturn(Map.of("result", "approved"));
        Mockito.when(runStateTxService.approveHumanTakeover(Mockito.any()))
                .thenReturn(new GateActionResult(completedGate, run));

        service.completeTakeover(gateId, new CompleteTakeoverCommand(4L, "Continue", null, false, TakeoverCompletionMode.APPROVE_AND_CONTINUE), user);

        ArgumentCaptor<GateCommitIdentityResolver.ApprovalIdentity> identityCaptor =
                ArgumentCaptor.forClass(GateCommitIdentityResolver.ApprovalIdentity.class);
        Mockito.verify(gateApproveCommitService).commitApproveRepositories(
                Mockito.eq(run), Mockito.eq(gate), Mockito.eq("Continue"), Mockito.eq("flow-configurator"),
                identityCaptor.capture());
        Assertions.assertEquals("flow-configurator", identityCaptor.getValue().authorName());
        Assertions.assertEquals("runtime", identityCaptor.getValue().committerName());

        ArgumentCaptor<RunStateTxService.HumanTakeoverApprovalCommand> commandCaptor =
                ArgumentCaptor.forClass(RunStateTxService.HumanTakeoverApprovalCommand.class);
        Mockito.verify(runStateTxService).approveHumanTakeover(commandCaptor.capture());
        Assertions.assertEquals(
                "approve_and_continue",
                commandCaptor.getValue().completedPayload().get("takeover_completion_mode")
        );
        Assertions.assertEquals(4L, commandCaptor.getValue().expectedGateVersion());
        Assertions.assertEquals("flow-configurator", commandCaptor.getValue().actorId());
        Assertions.assertEquals("{\"result\":\"approved\"}", commandCaptor.getValue().stepSummaryJson());
        Mockito.verify(runBranchSyncService, Mockito.never())
                .fetchBranch(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(runBranchSyncService, Mockito.never())
                .resetWorkBranchToCommit(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(runStateTxService, Mockito.never()).completeHumanTakeover(Mockito.any(), Mockito.anyBoolean());
        Mockito.verify(gateTransitionService, Mockito.never()).applyTransition(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void completeTakeoverReturnToGateReturnsGateToAwaitingDecision() {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId).projectId(PROJECT_ID)
                .status(RunStatus.HUMAN_TAKEOVER)
                .workBranch("run/" + runId)
                .flowSnapshotJson("{}")
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .nodeId("review-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.TAKEOVER_IN_PROGRESS)
                .payloadJson("{\"takeover\":{\"origin_approval_phase\":\"AWAITING_ASSIGNEE_DECISION\"},\"takeover_branch\":\"run/" + runId + "\",\"takeover_base_head_sha\":\"abc123\",\"takeover_remote_name\":\"origin\",\"takeover_mode\":\"local\"}")
                .resourceVersion(4L)
                .openedAt(Instant.parse("2026-06-27T10:00:00Z"))
                .build();
        GateInstanceEntity completedGate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .nodeId("review-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_ASSIGNEE_DECISION)
                .resourceVersion(5L)
                .openedAt(gate.getOpenedAt())
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("review-change")
                .nodeKind("human_approval")
                .attemptNo(1)
                .status(NodeExecutionStatus.WAITING_GATE)
                .startedAt(Instant.parse("2026-06-27T09:00:00Z"))
                .build();
        NodeModel node = NodeModel.builder()
                .id("review-change")
                .allowedRoles(List.of(Role.FLOW_CONFIGURATOR.name()))
                .build();
        User user = User.builder()
                .id(UUID.randomUUID())
                .username("flow-configurator")
                .role(Role.FLOW_CONFIGURATOR)
                .roles(Set.of(Role.FLOW_CONFIGURATOR))
                .build();

        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run), Optional.of(run));
        Mockito.when(nodeExecutionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        Mockito.when(gateDecisionPolicyService.parseFlowSnapshot(run)).thenReturn(FlowModel.builder().build());
        Mockito.when(gateDecisionPolicyService.requireNode(Mockito.any(), Mockito.eq("review-change"))).thenReturn(node);
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("flow-configurator");
        Mockito.when(clockPort.now()).thenReturn(Instant.parse("2026-06-27T10:20:00Z"));
        Mockito.when(runStateTxService.returnHumanTakeoverToGate(
                        Mockito.eq(runId),
                        Mockito.eq(gateId),
                        Mockito.eq(executionId),
                        Mockito.eq(4L),
                        Mockito.any(),
                        Mockito.eq("flow-configurator"),
                        Mockito.any()))
                .thenReturn(new GateActionResult(completedGate, run));

        GateActionResult result = service.completeTakeover(gateId, new CompleteTakeoverCommand(4L, "Continue", null, false, TakeoverCompletionMode.RETURN_TO_GATE), user);

        Assertions.assertEquals(GateStatus.AWAITING_ASSIGNEE_DECISION, result.gate().getStatus());
        ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<Map<String, Object>> auditPayloadCaptor = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(runStateTxService).returnHumanTakeoverToGate(
                Mockito.eq(runId),
                Mockito.eq(gateId),
                Mockito.eq(executionId),
                Mockito.eq(4L),
                payloadCaptor.capture(),
                Mockito.eq("flow-configurator"),
                auditPayloadCaptor.capture()
        );
        Map<String, Object> payload = payloadCaptor.getValue();
        Assertions.assertEquals("return_to_gate", payload.get("takeover_completion_mode"));
        Assertions.assertEquals("flow-configurator", payload.get("takeover_completed_by"));
        Assertions.assertEquals(Instant.parse("2026-06-27T10:20:00Z"), payload.get("takeover_completed_at"));
        Assertions.assertEquals("abc123", auditPayloadCaptor.getValue().get("takeover_base_head_sha"));
        Assertions.assertEquals("Continue", auditPayloadCaptor.getValue().get("comment"));
        Assertions.assertNull(auditPayloadCaptor.getValue().get("takeover_remote_head_sha"));
        Assertions.assertEquals(List.of(), auditPayloadCaptor.getValue().get("takeover_completed_repositories"));
        Assertions.assertEquals("return_to_gate", auditPayloadCaptor.getValue().get("completion_mode"));
        Assertions.assertEquals("awaiting_assignee_decision", auditPayloadCaptor.getValue().get("gate_status_after"));
        Assertions.assertEquals("waiting_gate", auditPayloadCaptor.getValue().get("run_status_after"));
        Mockito.verify(gateApproveCommitService, Mockito.never()).commitApproveRepositories(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(gateTransitionService, Mockito.never()).applyTransition(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(runStateTxService, Mockito.never()).completeHumanTakeover(Mockito.any(), Mockito.anyBoolean());
        ArgumentCaptor<String> eventCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Map<String, Object>> requestedAuditPayloadCaptor = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(auditTxService).appendAudit(
                Mockito.eq(runId),
                Mockito.eq(executionId),
                Mockito.eq(gateId),
                eventCaptor.capture(),
                Mockito.eq(ActorType.HUMAN),
                Mockito.eq("flow-configurator"),
                requestedAuditPayloadCaptor.capture()
        );
        Assertions.assertEquals(
                List.of(AuditEvent.HUMAN_TAKEOVER_CONTINUE_REQUESTED),
                eventCaptor.getAllValues()
        );
        Assertions.assertEquals("return_to_gate", requestedAuditPayloadCaptor.getValue().get("completion_mode"));
        Mockito.verify(auditTxService, Mockito.never()).appendAudit(
                Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.eq("gate_approve_commit_created"),
                Mockito.any(), Mockito.any(), Mockito.any()
        );
    }

    @Test
    void completeTakeoverPreservesReusableApprovalHeadBasedOnFetchedRemoteCommit() {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId).projectId(PROJECT_ID)
                .status(RunStatus.HUMAN_TAKEOVER)
                .workBranch("run/" + runId)
                .flowSnapshotJson("{}")
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .nodeId("review-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.TAKEOVER_IN_PROGRESS)
                .payloadJson("{\"takeover\":{\"origin_approval_phase\":\"AWAITING_ASSIGNEE_DECISION\"},\"takeover_branch\":\"run/" + runId + "\",\"takeover_base_head_sha\":\"abc123\",\"takeover_remote_name\":\"origin\"}")
                .resourceVersion(4L)
                .openedAt(Instant.parse("2026-06-27T10:00:00Z"))
                .build();
        GateInstanceEntity completedGate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .nodeId("review-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.APPROVED)
                .resourceVersion(5L)
                .openedAt(gate.getOpenedAt())
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("review-change")
                .nodeKind("human_approval")
                .attemptNo(1)
                .status(NodeExecutionStatus.WAITING_GATE)
                .startedAt(Instant.parse("2026-06-27T09:00:00Z"))
                .build();
        NodeModel node = NodeModel.builder()
                .id("review-change")
                .allowedRoles(List.of(Role.FLOW_CONFIGURATOR.name()))
                .build();
        User user = User.builder()
                .id(UUID.randomUUID())
                .username("flow-configurator")
                .role(Role.FLOW_CONFIGURATOR)
                .roles(Set.of(Role.FLOW_CONFIGURATOR))
                .build();

        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run), Optional.of(run));
        Mockito.when(nodeExecutionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        Mockito.when(gateDecisionPolicyService.parseFlowSnapshot(run)).thenReturn(FlowModel.builder().build());
        Mockito.when(gateDecisionPolicyService.requireNode(Mockito.any(), Mockito.eq("review-change"))).thenReturn(node);
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("flow-configurator");
        Mockito.when(clockPort.now()).thenReturn(Instant.parse("2026-06-27T10:20:00Z"));
        Mockito.when(runBranchSyncService.fetchBranch(
                        Mockito.eq(run),
                        Mockito.any(RunRepositoryWorkspace.class),
                        Mockito.eq("origin"),
                        Mockito.eq("run/" + runId)))
                .thenReturn("abc123");
        Mockito.when(runBranchSyncService.isAncestor(
                        Mockito.eq(run),
                        Mockito.any(RunRepositoryWorkspace.class),
                        Mockito.eq("abc123"),
                        Mockito.eq("abc123")))
                .thenReturn(true);
        Mockito.when(gateApproveCommitService.reusableApprovalHeadOnBase(
                        Mockito.eq(run),
                        Mockito.eq(gate),
                        Mockito.any(RunRepositoryWorkspace.class),
                        Mockito.eq("abc123")))
                .thenReturn(Optional.of("approval-commit-sha"));
        Mockito.when(gateStepSummaryBuilder.buildGateApproveStepSummary(node, execution, "Continue"))
                .thenReturn(Map.of("result", "approved"));
        Mockito.when(runStateTxService.approveHumanTakeover(Mockito.any()))
                .thenReturn(new GateActionResult(completedGate, run));

        service.completeTakeover(gateId, new CompleteTakeoverCommand(4L, "Continue", null, true, TakeoverCompletionMode.APPROVE_AND_CONTINUE), user);

        Mockito.verify(runBranchSyncService, Mockito.never()).resetWorkBranchToCommit(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(runStateTxService).approveHumanTakeover(Mockito.any());
        Mockito.verify(runStateTxService, Mockito.never()).completeHumanTakeover(Mockito.any(), Mockito.anyBoolean());
    }

    @Test
    void completeTakeoverRoutesApprovalAuditsThroughAtomicAggregate() {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId).projectId(PROJECT_ID)
                .status(RunStatus.HUMAN_TAKEOVER)
                .workBranch("run/" + runId)
                .flowSnapshotJson("{}")
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .nodeId("review-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.TAKEOVER_IN_PROGRESS)
                .payloadJson("""
                        {
                          "takeover": {"origin_approval_phase":"AWAITING_ASSIGNEE_DECISION"},
                          "takeover_branch": "run/%s",
                          "takeover_base_head_sha": "abc123",
                          "takeover_remote_name": "origin",
                          "takeover_repositories": [
                            {"alias": "main", "branch": "run/%s", "remote_name": "origin", "base_head_sha": "abc123"},
                            {"alias": "front", "branch": "run/%s-front", "remote_name": "upstream", "base_head_sha": "front123"}
                          ]
                        }
                        """.formatted(runId, runId, runId))
                .resourceVersion(4L)
                .openedAt(Instant.parse("2026-06-27T10:00:00Z"))
                .build();
        GateInstanceEntity completedGate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .nodeId("review-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.APPROVED)
                .resourceVersion(5L)
                .openedAt(gate.getOpenedAt())
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("review-change")
                .nodeKind("human_approval")
                .attemptNo(1)
                .status(NodeExecutionStatus.WAITING_GATE)
                .startedAt(Instant.parse("2026-06-27T09:00:00Z"))
                .build();
        NodeModel node = NodeModel.builder()
                .id("review-change")
                .allowedRoles(List.of(Role.FLOW_CONFIGURATOR.name()))
                .build();
        User user = User.builder()
                .id(UUID.randomUUID())
                .username("flow-configurator")
                .role(Role.FLOW_CONFIGURATOR)
                .roles(Set.of(Role.FLOW_CONFIGURATOR))
                .build();
        RunRepositoryWorkspace main = new RunRepositoryWorkspace(
                runId, "main", java.nio.file.Path.of("/tmp/run/main"),
                "https://example.com/main.git", "main", "run/" + runId, "abc123"
        );
        RunRepositoryWorkspace front = new RunRepositoryWorkspace(
                runId, "front", java.nio.file.Path.of("/tmp/run/front"),
                "https://example.com/front.git", "main", "run/" + runId + "-front", "front123"
        );

        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run), Optional.of(run));
        Mockito.when(nodeExecutionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        Mockito.when(gateDecisionPolicyService.parseFlowSnapshot(run)).thenReturn(FlowModel.builder().build());
        Mockito.when(gateDecisionPolicyService.requireNode(Mockito.any(), Mockito.eq("review-change"))).thenReturn(node);
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("flow-configurator");
        Mockito.when(clockPort.now()).thenReturn(Instant.parse("2026-06-27T10:20:00Z"));
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(main, front));
        Mockito.when(runBranchSyncService.fetchBranch(
                        Mockito.eq(run),
                        Mockito.eq(main),
                        Mockito.eq("origin"),
                        Mockito.eq("run/" + runId)))
                .thenReturn("def456");
        Mockito.when(runBranchSyncService.fetchBranch(
                        Mockito.eq(run),
                        Mockito.eq(front),
                        Mockito.eq("upstream"),
                        Mockito.eq("run/" + runId + "-front")))
                .thenReturn("front456");
        Mockito.when(runBranchSyncService.isAncestor(
                        Mockito.eq(run),
                        Mockito.eq(main),
                        Mockito.eq("abc123"),
                        Mockito.eq("def456")))
                .thenReturn(true);
        Mockito.when(runBranchSyncService.isAncestor(
                        Mockito.eq(run),
                        Mockito.eq(front),
                        Mockito.eq("front123"),
                        Mockito.eq("front456")))
                .thenReturn(true);
        Mockito.when(gateStepSummaryBuilder.buildGateApproveStepSummary(node, execution, "Continue"))
                .thenReturn(Map.of("result", "approved"));
        Mockito.when(runStateTxService.approveHumanTakeover(Mockito.any()))
                .thenReturn(new GateActionResult(completedGate, run));

        service.completeTakeover(gateId, new CompleteTakeoverCommand(4L, "Continue", null, false, TakeoverCompletionMode.APPROVE_AND_CONTINUE), user);

        ArgumentCaptor<String> eventCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Map<String, Object>> requestedAuditPayloadCaptor = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(auditTxService).appendAudit(
                Mockito.eq(runId),
                Mockito.eq(executionId),
                Mockito.eq(gateId),
                eventCaptor.capture(),
                Mockito.eq(ActorType.HUMAN),
                Mockito.eq("flow-configurator"),
                requestedAuditPayloadCaptor.capture()
        );
        Assertions.assertEquals(
                List.of(AuditEvent.HUMAN_TAKEOVER_CONTINUE_REQUESTED),
                eventCaptor.getAllValues()
        );
        Assertions.assertEquals("approve_and_continue", requestedAuditPayloadCaptor.getValue().get("completion_mode"));
        ArgumentCaptor<RunStateTxService.HumanTakeoverApprovalCommand> commandCaptor =
                ArgumentCaptor.forClass(RunStateTxService.HumanTakeoverApprovalCommand.class);
        Mockito.verify(runStateTxService).approveHumanTakeover(commandCaptor.capture());
        Assertions.assertEquals("def456", commandCaptor.getValue().completedPayload().get("takeover_remote_head_sha"));
        Assertions.assertEquals(
                List.of(
                        completedRepository("main", "run/" + runId, "origin", "abc123", "def456"),
                        completedRepository("front", "run/" + runId + "-front", "upstream", "front123", "front456")
                ),
                commandCaptor.getValue().completedPayload().get("takeover_completed_repositories")
        );
        Assertions.assertTrue(commandCaptor.getValue().approveCommitAuditPayload().toString().contains("commit_sha"));
        Assertions.assertEquals("Continue", commandCaptor.getValue().completionAuditPayload().get("comment"));
        Assertions.assertEquals("def456", commandCaptor.getValue().completionAuditPayload().get("takeover_remote_head_sha"));
        Assertions.assertEquals(
                List.of(
                        completedRepository("main", "run/" + runId, "origin", "abc123", "def456"),
                        completedRepository("front", "run/" + runId + "-front", "upstream", "front123", "front456")
                ),
                commandCaptor.getValue().completionAuditPayload().get("takeover_completed_repositories")
        );
        Assertions.assertEquals("approve_and_continue", commandCaptor.getValue().completionAuditPayload().get("completion_mode"));
        Assertions.assertEquals("approved", commandCaptor.getValue().completionAuditPayload().get("gate_status_after"));
        Assertions.assertEquals("running", commandCaptor.getValue().completionAuditPayload().get("run_status_after"));
        Mockito.verify(runBranchSyncService).resetWorkBranchToCommit(
                Mockito.eq(run),
                Mockito.any(RunRepositoryWorkspace.class),
                Mockito.eq("run/" + runId),
                Mockito.eq("def456"));
    }

    @Test
    void completeTakeoverSerializesGitThroughFinalDatabaseCompletionPerRun() throws Exception {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId).projectId(PROJECT_ID)
                .status(RunStatus.HUMAN_TAKEOVER)
                .workBranch("run/" + runId)
                .targetBranch("main")
                .flowSnapshotJson("{}")
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .nodeId("review-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.TAKEOVER_IN_PROGRESS)
                .payloadJson("{\"takeover\":{\"origin_approval_phase\":\"AWAITING_ASSIGNEE_DECISION\"},\"takeover_branch\":\"run/" + runId + "\",\"takeover_base_head_sha\":\"abc123\",\"takeover_remote_name\":\"origin\",\"takeover_mode\":\"ide\"}")
                .resourceVersion(4L)
                .openedAt(Instant.parse("2026-06-27T10:00:00Z"))
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("review-change")
                .nodeKind("human_approval")
                .attemptNo(1)
                .status(NodeExecutionStatus.WAITING_GATE)
                .startedAt(Instant.parse("2026-06-27T09:00:00Z"))
                .build();
        NodeModel node = NodeModel.builder()
                .id("review-change")
                .allowedRoles(List.of(Role.FLOW_CONFIGURATOR.name()))
                .build();
        User user = User.builder()
                .id(UUID.randomUUID())
                .username("flow-configurator")
                .role(Role.FLOW_CONFIGURATOR)
                .roles(Set.of(Role.FLOW_CONFIGURATOR))
                .build();
        CountDownLatch secondPreflightRead = new CountDownLatch(1);
        CountDownLatch firstGitStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstGit = new CountDownLatch(1);
        CountDownLatch secondGitStarted = new CountDownLatch(1);
        CountDownLatch firstDatabaseCompletionStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstDatabaseCompletion = new CountDownLatch(1);
        AtomicInteger gateReads = new AtomicInteger();
        AtomicInteger gitFetches = new AtomicInteger();
        AtomicInteger completions = new AtomicInteger();

        Mockito.doAnswer(invocation -> {
            GateInstanceEntity currentGate = invocation.getArgument(0);
            Long expectedVersion = invocation.getArgument(1);
            if (currentGate.getStatus() != GateStatus.TAKEOVER_IN_PROGRESS
                    || currentGate.getResourceVersion() != expectedVersion) {
                throw new ConflictException("expected_gate_version mismatch");
            }
            return null;
        }).when(gateDecisionPolicyService).validateCompleteTakeoverGateState(Mockito.any(), Mockito.anyLong());

        Mockito.when(gateRepository.findById(gateId)).thenAnswer(invocation -> {
            if (gateReads.incrementAndGet() == 3) {
                secondPreflightRead.countDown();
            }
            return Optional.of(gate);
        });
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(nodeExecutionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        Mockito.when(gateDecisionPolicyService.parseFlowSnapshot(run)).thenReturn(FlowModel.builder().build());
        Mockito.when(gateDecisionPolicyService.requireNode(Mockito.any(), Mockito.eq("review-change"))).thenReturn(node);
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("flow-configurator");
        Mockito.when(runBranchSyncService.fetchBranch(
                        Mockito.eq(run),
                        Mockito.any(RunRepositoryWorkspace.class),
                        Mockito.eq("origin"),
                        Mockito.eq("run/" + runId)))
                .thenAnswer(invocation -> {
                    if (gitFetches.incrementAndGet() == 1) {
                        firstGitStarted.countDown();
                        Assertions.assertTrue(releaseFirstGit.await(5, TimeUnit.SECONDS));
                    } else {
                        secondGitStarted.countDown();
                    }
                    return "def456";
                });
        Mockito.when(runBranchSyncService.isAncestor(
                        Mockito.eq(run),
                        Mockito.any(RunRepositoryWorkspace.class),
                        Mockito.eq("abc123"),
                        Mockito.eq("def456")))
                .thenReturn(true);
        Mockito.when(runStateTxService.returnHumanTakeoverToGate(
                        Mockito.eq(runId),
                        Mockito.eq(gateId),
                        Mockito.eq(executionId),
                        Mockito.eq(4L),
                        Mockito.any(),
                        Mockito.eq("flow-configurator"),
                        Mockito.any()))
                .thenAnswer(invocation -> {
                    if (completions.incrementAndGet() == 1) {
                        firstDatabaseCompletionStarted.countDown();
                        Assertions.assertTrue(releaseFirstDatabaseCompletion.await(5, TimeUnit.SECONDS));
                        gate.setStatus(GateStatus.AWAITING_ASSIGNEE_DECISION);
                        gate.setResourceVersion(5L);
                    }
                    return new GateActionResult(gate, run);
                });

        CompleteTakeoverCommand command = new CompleteTakeoverCommand(
                4L,
                "Continue",
                null,
                false,
                TakeoverCompletionMode.RETURN_TO_GATE
        );
        CompletableFuture<GateActionResult> first = CompletableFuture.supplyAsync(
                () -> service.completeTakeover(gateId, command, user)
        );
        Assertions.assertTrue(firstGitStarted.await(5, TimeUnit.SECONDS));
        CompletableFuture<GateActionResult> second = CompletableFuture.supplyAsync(
                () -> service.completeTakeover(gateId, command, user)
        );
        Assertions.assertTrue(secondPreflightRead.await(5, TimeUnit.SECONDS));
        Assertions.assertFalse(secondGitStarted.await(100, TimeUnit.MILLISECONDS));

        releaseFirstGit.countDown();
        Assertions.assertTrue(firstDatabaseCompletionStarted.await(5, TimeUnit.SECONDS));
        Assertions.assertFalse(secondGitStarted.await(100, TimeUnit.MILLISECONDS));

        releaseFirstDatabaseCompletion.countDown();
        first.join();
        CompletionException loser = Assertions.assertThrows(CompletionException.class, second::join);
        Assertions.assertInstanceOf(ConflictException.class, loser.getCause());
        Assertions.assertFalse(secondGitStarted.await(100, TimeUnit.MILLISECONDS));
        Assertions.assertEquals(1, gitFetches.get());
        Assertions.assertEquals(1, completions.get());
    }

    @Test
    void completeTakeoverAppendsValidationFailedAuditEventForConflict() {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId).projectId(PROJECT_ID)
                .status(RunStatus.HUMAN_TAKEOVER)
                .workBranch("run/" + runId)
                .flowSnapshotJson("{}")
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .nodeId("review-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.TAKEOVER_IN_PROGRESS)
                .payloadJson("{\"takeover\":{\"origin_approval_phase\":\"AWAITING_ASSIGNEE_DECISION\"},\"takeover_branch\":\"run/" + runId + "\",\"takeover_base_head_sha\":\"abc123\",\"takeover_remote_name\":\"origin\"}")
                .resourceVersion(4L)
                .openedAt(Instant.parse("2026-06-27T10:00:00Z"))
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("review-change")
                .nodeKind("human_approval")
                .attemptNo(1)
                .status(NodeExecutionStatus.WAITING_GATE)
                .startedAt(Instant.parse("2026-06-27T09:00:00Z"))
                .build();
        NodeModel node = NodeModel.builder()
                .id("review-change")
                .allowedRoles(List.of(Role.FLOW_CONFIGURATOR.name()))
                .build();
        User user = User.builder()
                .id(UUID.randomUUID())
                .username("flow-configurator")
                .role(Role.FLOW_CONFIGURATOR)
                .roles(Set.of(Role.FLOW_CONFIGURATOR))
                .build();

        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(nodeExecutionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        Mockito.when(gateDecisionPolicyService.parseFlowSnapshot(run)).thenReturn(FlowModel.builder().build());
        Mockito.when(gateDecisionPolicyService.requireNode(Mockito.any(), Mockito.eq("review-change"))).thenReturn(node);
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("flow-configurator");
        Mockito.when(runBranchSyncService.fetchBranch(
                        Mockito.eq(run),
                        Mockito.any(RunRepositoryWorkspace.class),
                        Mockito.eq("origin"),
                        Mockito.eq("run/" + runId)))
                .thenReturn("abc123");
        Mockito.when(runBranchSyncService.isAncestor(
                        Mockito.eq(run),
                        Mockito.any(RunRepositoryWorkspace.class),
                        Mockito.eq("abc123"),
                        Mockito.eq("abc123")))
                .thenReturn(true);

        Assertions.assertThrows(
                ConflictException.class,
                () -> service.completeTakeover(gateId, new CompleteTakeoverCommand(4L, "Continue", null, false, TakeoverCompletionMode.APPROVE_AND_CONTINUE), user)
        );

        ArgumentCaptor<String> eventCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Map<String, Object>> auditPayloadCaptor = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(auditTxService, Mockito.times(2)).appendAudit(
                Mockito.eq(runId),
                Mockito.eq(executionId),
                Mockito.eq(gateId),
                eventCaptor.capture(),
                Mockito.eq(ActorType.HUMAN),
                Mockito.eq("flow-configurator"),
                auditPayloadCaptor.capture()
        );
        Assertions.assertEquals(
                List.of(AuditEvent.HUMAN_TAKEOVER_CONTINUE_REQUESTED, AuditEvent.HUMAN_TAKEOVER_VALIDATION_FAILED),
                eventCaptor.getAllValues()
        );
        Assertions.assertEquals(
                List.of("approve_and_continue", "approve_and_continue"),
                auditPayloadCaptor.getAllValues().stream().map(payload -> payload.get("completion_mode")).toList()
        );
        Map<String, Object> failurePayload = auditPayloadCaptor.getAllValues().get(1);
        Assertions.assertEquals("abc123", failurePayload.get("takeover_remote_head_sha"));
        Assertions.assertEquals(
                List.of(completedRepository("main", "run/" + runId, "origin", "abc123", "abc123")),
                failurePayload.get("takeover_completed_repositories")
        );
    }

    @Test
    void completeTakeoverAppendsCompletionModeToFetchFailedAudit() {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId).projectId(PROJECT_ID)
                .status(RunStatus.HUMAN_TAKEOVER)
                .workBranch("run/" + runId)
                .flowSnapshotJson("{}")
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .nodeId("review-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.TAKEOVER_IN_PROGRESS)
                .payloadJson("{\"takeover\":{\"origin_approval_phase\":\"AWAITING_ASSIGNEE_DECISION\"},\"takeover_branch\":\"run/" + runId + "\",\"takeover_base_head_sha\":\"abc123\",\"takeover_remote_name\":\"origin\"}")
                .resourceVersion(4L)
                .openedAt(Instant.parse("2026-06-27T10:00:00Z"))
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("review-change")
                .nodeKind("human_approval")
                .attemptNo(1)
                .status(NodeExecutionStatus.WAITING_GATE)
                .startedAt(Instant.parse("2026-06-27T09:00:00Z"))
                .build();
        NodeModel node = NodeModel.builder()
                .id("review-change")
                .allowedRoles(List.of(Role.FLOW_CONFIGURATOR.name()))
                .build();
        User user = User.builder()
                .id(UUID.randomUUID())
                .username("flow-configurator")
                .role(Role.FLOW_CONFIGURATOR)
                .roles(Set.of(Role.FLOW_CONFIGURATOR))
                .build();

        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(nodeExecutionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        Mockito.when(gateDecisionPolicyService.parseFlowSnapshot(run)).thenReturn(FlowModel.builder().build());
        Mockito.when(gateDecisionPolicyService.requireNode(Mockito.any(), Mockito.eq("review-change"))).thenReturn(node);
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("flow-configurator");
        Mockito.when(runBranchSyncService.fetchBranch(
                        Mockito.eq(run),
                        Mockito.any(RunRepositoryWorkspace.class),
                        Mockito.eq("origin"),
                        Mockito.eq("run/" + runId)))
                .thenThrow(new IllegalStateException("remote unavailable"));

        Assertions.assertThrows(
                IllegalStateException.class,
                () -> service.completeTakeover(gateId, new CompleteTakeoverCommand(
                        4L, "Continue", null, false, TakeoverCompletionMode.RETURN_TO_GATE
                ), user)
        );

        ArgumentCaptor<String> eventCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Map<String, Object>> auditPayloadCaptor = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(auditTxService, Mockito.times(2)).appendAudit(
                Mockito.eq(runId),
                Mockito.eq(executionId),
                Mockito.eq(gateId),
                eventCaptor.capture(),
                Mockito.eq(ActorType.HUMAN),
                Mockito.eq("flow-configurator"),
                auditPayloadCaptor.capture()
        );
        Assertions.assertEquals(
                List.of(AuditEvent.HUMAN_TAKEOVER_CONTINUE_REQUESTED, AuditEvent.HUMAN_TAKEOVER_FETCH_FAILED),
                eventCaptor.getAllValues()
        );
        Assertions.assertEquals(
                List.of("return_to_gate", "return_to_gate"),
                auditPayloadCaptor.getAllValues().stream().map(payload -> payload.get("completion_mode")).toList()
        );
    }

    @Test
    void completeTakeoverRejectsDuplicateRepositoryAliasesWithTerminalValidationAudit() {
        CompletionFixture fixture = completionFixture();
        fixture.gate().setPayloadJson("""
                {
                  "takeover": {"origin_approval_phase":"AWAITING_ASSIGNEE_DECISION"},
                          "takeover_branch": "run/%s",
                  "takeover_base_head_sha": "abc123",
                  "takeover_remote_name": "origin",
                  "takeover_repositories": [
                    {"alias": "main", "branch": "run/%s", "remote_name": "origin", "base_head_sha": "abc123"},
                    {"alias": "main", "branch": "run/%s-copy", "remote_name": "upstream", "base_head_sha": "copy123"}
                  ]
                }
                """.formatted(fixture.runId(), fixture.runId(), fixture.runId()));

        ValidationException error = Assertions.assertThrows(
                ValidationException.class,
                () -> service.completeTakeover(
                        fixture.gateId(),
                        new CompleteTakeoverCommand(4L, "Continue", null, false, TakeoverCompletionMode.RETURN_TO_GATE),
                        fixture.user()
                )
        );

        Assertions.assertEquals("Duplicate takeover repository alias: main", error.getMessage());
        ArgumentCaptor<String> eventCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(auditTxService, Mockito.times(2)).appendAudit(
                Mockito.eq(fixture.runId()), Mockito.eq(fixture.executionId()), Mockito.eq(fixture.gateId()),
                eventCaptor.capture(), Mockito.eq(ActorType.HUMAN), Mockito.eq("flow-configurator"), payloadCaptor.capture()
        );
        Assertions.assertEquals(
                List.of(AuditEvent.HUMAN_TAKEOVER_CONTINUE_REQUESTED, AuditEvent.HUMAN_TAKEOVER_VALIDATION_FAILED),
                eventCaptor.getAllValues()
        );
        Map<String, Object> failure = payloadCaptor.getAllValues().get(1);
        Assertions.assertEquals("return_to_gate", failure.get("completion_mode"));
        Assertions.assertEquals("takeover_metadata_invalid", failure.get("error_code"));
        Assertions.assertEquals("main", failure.get("repository_alias"));
        Assertions.assertEquals("Takeover repository metadata is invalid", failure.get("error_message"));
    }

    @Test
    void completeTakeoverRejectsNullAndBlankFetchedHeadsWithSafeFetchAudit() {
        CompletionFixture fixture = completionFixture();
        Mockito.when(runBranchSyncService.fetchBranch(
                        Mockito.eq(fixture.run()), Mockito.any(RunRepositoryWorkspace.class),
                        Mockito.eq("origin"), Mockito.eq("run/" + fixture.runId())))
                .thenReturn(null, "   ");

        for (int attempt = 0; attempt < 2; attempt++) {
            Assertions.assertThrows(
                    RuntimeException.class,
                    () -> service.completeTakeover(
                            fixture.gateId(),
                            new CompleteTakeoverCommand(4L, "Continue", null, false, TakeoverCompletionMode.RETURN_TO_GATE),
                            fixture.user()
                    )
            );

            ArgumentCaptor<String> eventCaptor = ArgumentCaptor.forClass(String.class);
            ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
            Mockito.verify(auditTxService, Mockito.times(2)).appendAudit(
                    Mockito.eq(fixture.runId()), Mockito.eq(fixture.executionId()), Mockito.eq(fixture.gateId()),
                    eventCaptor.capture(), Mockito.eq(ActorType.HUMAN), Mockito.eq("flow-configurator"), payloadCaptor.capture()
            );
            Assertions.assertEquals(AuditEvent.HUMAN_TAKEOVER_FETCH_FAILED, eventCaptor.getAllValues().get(1));
            Map<String, Object> failure = payloadCaptor.getAllValues().get(1);
            Assertions.assertEquals("return_to_gate", failure.get("completion_mode"));
            Assertions.assertEquals("takeover_remote_head_invalid", failure.get("error_code"));
            Assertions.assertEquals("main", failure.get("repository_alias"));
            Assertions.assertEquals("Fetched repository head is missing", failure.get("error_message"));
            Mockito.clearInvocations(auditTxService);
        }
        Mockito.verify(runBranchSyncService, Mockito.never()).resetWorkBranchToCommit(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void completeTakeoverSanitizesFetchFailureCredentialUrlAndPath() {
        CompletionFixture fixture = completionFixture();
        String secret = "https://alice:super-secret@example.com/repo.git /Users/alice/private/repo";
        ListAppender<ILoggingEvent> serviceAppender = attachAppender(HumanTakeoverService.class);
        ListAppender<ILoggingEvent> globalAppender = attachAppender(GlobalExceptionHandler.class);
        Mockito.when(runBranchSyncService.fetchBranch(
                        Mockito.eq(fixture.run()), Mockito.any(RunRepositoryWorkspace.class),
                        Mockito.eq("origin"), Mockito.eq("run/" + fixture.runId())))
                .thenThrow(new IllegalStateException(secret));

        IllegalStateException error = Assertions.assertThrows(
                IllegalStateException.class,
                () -> service.completeTakeover(
                        fixture.gateId(),
                        new CompleteTakeoverCommand(4L, "Continue", null, false, TakeoverCompletionMode.RETURN_TO_GATE),
                        fixture.user()
                )
        );
        ResponseEntity<ApiError> response = new GlobalExceptionHandler().handleUnhandled(error);

        ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(auditTxService, Mockito.times(2)).appendAudit(
                Mockito.eq(fixture.runId()), Mockito.eq(fixture.executionId()), Mockito.eq(fixture.gateId()),
                Mockito.anyString(), Mockito.eq(ActorType.HUMAN), Mockito.eq("flow-configurator"), payloadCaptor.capture()
        );
        Map<String, Object> failure = payloadCaptor.getAllValues().get(1);
        Assertions.assertEquals("takeover_repository_fetch_failed", failure.get("error_code"));
        Assertions.assertEquals("main", failure.get("repository_alias"));
        Assertions.assertEquals("Repository fetch failed", failure.get("error_message"));
        String serviceLogs = renderedLogs(serviceAppender);
        String globalLogs = renderedLogs(globalAppender);
        Assertions.assertAll(
                () -> Assertions.assertNull(error.getCause(), "sanitized fetch exception must not retain the raw cause"),
                () -> Assertions.assertFalse(exceptionChainText(error).contains("super-secret")),
                () -> Assertions.assertFalse(exceptionChainText(error).contains("/Users/alice")),
                () -> Assertions.assertTrue(serviceLogs.contains("stage=fetch")),
                () -> Assertions.assertTrue(serviceLogs.contains("run_id=" + fixture.runId())),
                () -> Assertions.assertTrue(serviceLogs.contains("gate_id=" + fixture.gateId())),
                () -> Assertions.assertTrue(serviceLogs.contains("repository_alias=main")),
                () -> Assertions.assertTrue(serviceLogs.contains("error_class=IllegalStateException")),
                () -> Assertions.assertTrue(serviceAppender.list.stream()
                        .allMatch(event -> event.getThrowableProxy() == null)),
                () -> Assertions.assertFalse(serviceLogs.contains("super-secret")),
                () -> Assertions.assertFalse(serviceLogs.contains("/Users/alice")),
                () -> Assertions.assertFalse(globalLogs.contains("super-secret")),
                () -> Assertions.assertFalse(globalLogs.contains("/Users/alice")),
                () -> Assertions.assertFalse(error.toString().contains("super-secret")),
                () -> Assertions.assertFalse(error.toString().contains("/Users/alice")),
                () -> Assertions.assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode()),
                () -> Assertions.assertEquals("internal_error", response.getBody().error().code()),
                () -> Assertions.assertEquals("Internal server error", response.getBody().error().message()),
                () -> Assertions.assertFalse(response.getBody().toString().contains("super-secret")),
                () -> Assertions.assertFalse(response.getBody().toString().contains("/Users/alice"))
        );
    }

    @Test
    void completeTakeoverFetchFailureRetainsEarlierRepositoryHeadsInOrder() {
        CompletionFixture fixture = completionFixture();
        RunRepositoryWorkspace main = new RunRepositoryWorkspace(
                fixture.runId(), "main", java.nio.file.Path.of("/tmp/run/main"),
                "https://example.com/main.git", "main", "run/" + fixture.runId(), "abc123"
        );
        RunRepositoryWorkspace front = new RunRepositoryWorkspace(
                fixture.runId(), "front", java.nio.file.Path.of("/tmp/run/front"),
                "https://example.com/front.git", "main", "run/" + fixture.runId() + "-front", "front123"
        );
        fixture.gate().setPayloadJson("""
                {
                  "takeover": {"origin_approval_phase":"AWAITING_ASSIGNEE_DECISION"},
                          "takeover_branch": "run/%s",
                  "takeover_base_head_sha": "abc123",
                  "takeover_remote_name": "origin",
                  "takeover_repositories": [
                    {"alias": "main", "branch": "run/%s", "remote_name": "origin", "base_head_sha": "abc123"},
                    {"alias": "front", "branch": "run/%s-front", "remote_name": "upstream", "base_head_sha": "front123"}
                  ]
                }
                """.formatted(fixture.runId(), fixture.runId(), fixture.runId()));
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(fixture.run())).thenReturn(List.of(main, front));
        Mockito.when(runBranchSyncService.fetchBranch(
                fixture.run(), main, "origin", "run/" + fixture.runId())).thenReturn("def456");
        Mockito.when(runBranchSyncService.isAncestor(
                fixture.run(), main, "abc123", "def456")).thenReturn(true);
        Mockito.when(runBranchSyncService.fetchBranch(
                fixture.run(), front, "upstream", "run/" + fixture.runId() + "-front"))
                .thenThrow(new IllegalStateException("https://alice:secret@example.com/repo.git /tmp/private/repo"));

        Assertions.assertThrows(
                RuntimeException.class,
                () -> service.completeTakeover(
                        fixture.gateId(),
                        new CompleteTakeoverCommand(4L, "Continue", null, false, TakeoverCompletionMode.RETURN_TO_GATE),
                        fixture.user()
                )
        );

        ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(auditTxService, Mockito.times(2)).appendAudit(
                Mockito.eq(fixture.runId()), Mockito.eq(fixture.executionId()), Mockito.eq(fixture.gateId()),
                Mockito.anyString(), Mockito.eq(ActorType.HUMAN), Mockito.eq("flow-configurator"), payloadCaptor.capture()
        );
        Map<String, Object> failure = payloadCaptor.getAllValues().get(1);
        Assertions.assertEquals("front", failure.get("repository_alias"));
        Assertions.assertEquals("def456", failure.get("takeover_remote_head_sha"));
        Assertions.assertEquals(
                List.of(completedRepository("main", "run/" + fixture.runId(), "origin", "abc123", "def456")),
                failure.get("takeover_completed_repositories")
        );
    }

    @Test
    void completeTakeoverAuditsApprovalGitFailureAfterFetchWithCollectedHeads() {
        CompletionFixture fixture = completionFixture();
        ListAppender<ILoggingEvent> serviceAppender = attachAppender(HumanTakeoverService.class);
        ListAppender<ILoggingEvent> globalAppender = attachAppender(GlobalExceptionHandler.class);
        stubSuccessfulFetch(fixture, "def456");
        Mockito.when(gateApproveCommitService.commitApproveRepositories(
                        Mockito.eq(fixture.run()), Mockito.eq(fixture.gate()), Mockito.eq("Continue"),
                        Mockito.eq("flow-configurator"), Mockito.any()))
                .thenThrow(new IllegalStateException(
                        "https://alice:secret@example.com/repo.git /tmp/private/repo"
                ));

        IllegalStateException error = Assertions.assertThrows(
                IllegalStateException.class,
                () -> service.completeTakeover(
                        fixture.gateId(),
                        new CompleteTakeoverCommand(4L, "Continue", null, false, TakeoverCompletionMode.APPROVE_AND_CONTINUE),
                        fixture.user()
                )
        );
        ResponseEntity<ApiError> response = new GlobalExceptionHandler().handleUnhandled(error);

        ArgumentCaptor<String> eventCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(auditTxService, Mockito.times(2)).appendAudit(
                Mockito.eq(fixture.runId()), Mockito.eq(fixture.executionId()), Mockito.eq(fixture.gateId()),
                eventCaptor.capture(), Mockito.eq(ActorType.HUMAN), Mockito.eq("flow-configurator"), payloadCaptor.capture()
        );
        Assertions.assertEquals(AuditEvent.HUMAN_TAKEOVER_FETCH_FAILED, eventCaptor.getAllValues().get(1));
        Map<String, Object> failure = payloadCaptor.getAllValues().get(1);
        Assertions.assertEquals("takeover_approval_git_failed", failure.get("error_code"));
        Assertions.assertEquals("main", failure.get("repository_alias"));
        Assertions.assertEquals("def456", failure.get("takeover_remote_head_sha"));
        Assertions.assertEquals(1, ((List<?>) failure.get("takeover_completed_repositories")).size());
        String serviceLogs = renderedLogs(serviceAppender);
        String globalLogs = renderedLogs(globalAppender);
        Assertions.assertAll(
                () -> Assertions.assertNull(error.getCause(), "sanitized approval Git exception must not retain the raw cause"),
                () -> Assertions.assertFalse(exceptionChainText(error).contains("secret")),
                () -> Assertions.assertFalse(exceptionChainText(error).contains("/tmp/private")),
                () -> Assertions.assertTrue(serviceLogs.contains("stage=approval_git")),
                () -> Assertions.assertTrue(serviceLogs.contains("run_id=" + fixture.runId())),
                () -> Assertions.assertTrue(serviceLogs.contains("gate_id=" + fixture.gateId())),
                () -> Assertions.assertTrue(serviceLogs.contains("repository_alias=main")),
                () -> Assertions.assertTrue(serviceLogs.contains("error_class=IllegalStateException")),
                () -> Assertions.assertTrue(serviceAppender.list.stream()
                        .allMatch(event -> event.getThrowableProxy() == null)),
                () -> Assertions.assertFalse(serviceLogs.contains("secret")),
                () -> Assertions.assertFalse(serviceLogs.contains("/tmp/private")),
                () -> Assertions.assertFalse(globalLogs.contains("secret")),
                () -> Assertions.assertFalse(globalLogs.contains("/tmp/private")),
                () -> Assertions.assertFalse(failure.toString().contains("secret")),
                () -> Assertions.assertFalse(failure.toString().contains("/tmp/private")),
                () -> Assertions.assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode()),
                () -> Assertions.assertEquals("internal_error", response.getBody().error().code()),
                () -> Assertions.assertEquals("Internal server error", response.getBody().error().message()),
                () -> Assertions.assertFalse(response.getBody().toString().contains("secret")),
                () -> Assertions.assertFalse(response.getBody().toString().contains("/tmp/private"))
        );
    }

    private ListAppender<ILoggingEvent> attachAppender(Class<?> type) {
        Logger logger = (Logger) LoggerFactory.getLogger(type);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        return appender;
    }

    private String renderedLogs(ListAppender<ILoggingEvent> appender) {
        return appender.list.stream()
                .map(event -> event.getFormattedMessage() + " " + throwableProxyText(event.getThrowableProxy()))
                .collect(java.util.stream.Collectors.joining("\n"));
    }

    private String throwableProxyText(IThrowableProxy throwable) {
        if (throwable == null) {
            return "";
        }
        return throwable.getClassName() + ":" + throwable.getMessage() + " "
                + throwableProxyText(throwable.getCause());
    }

    private String exceptionChainText(Throwable error) {
        StringBuilder text = new StringBuilder();
        for (Throwable current = error; current != null; current = current.getCause()) {
            text.append(current.getClass().getName()).append(':').append(current.getMessage()).append('\n');
        }
        return text.toString();
    }

    @Test
    void completeTakeoverAuditsAtomicRevalidationConflictAfterFetchWithoutDuplicateCompletion() {
        CompletionFixture fixture = completionFixture();
        stubSuccessfulFetch(fixture, "def456");
        Mockito.when(gateStepSummaryBuilder.buildGateApproveStepSummary(
                fixture.node(), fixture.execution(), "Continue")).thenReturn(Map.of("result", "approved"));
        Mockito.when(runStateTxService.approveHumanTakeover(Mockito.any()))
                .thenThrow(new ConflictException("stale https://alice:secret@example.com/repo.git /tmp/private/repo"));

        Assertions.assertThrows(
                ConflictException.class,
                () -> service.completeTakeover(
                        fixture.gateId(),
                        new CompleteTakeoverCommand(4L, "Continue", null, false, TakeoverCompletionMode.APPROVE_AND_CONTINUE),
                        fixture.user()
                )
        );

        ArgumentCaptor<String> eventCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(auditTxService, Mockito.times(2)).appendAudit(
                Mockito.eq(fixture.runId()), Mockito.eq(fixture.executionId()), Mockito.eq(fixture.gateId()),
                eventCaptor.capture(), Mockito.eq(ActorType.HUMAN), Mockito.eq("flow-configurator"), payloadCaptor.capture()
        );
        Assertions.assertEquals(AuditEvent.HUMAN_TAKEOVER_VALIDATION_FAILED, eventCaptor.getAllValues().get(1));
        Map<String, Object> failure = payloadCaptor.getAllValues().get(1);
        Assertions.assertEquals("takeover_completion_validation_failed", failure.get("error_code"));
        Assertions.assertEquals("def456", failure.get("takeover_remote_head_sha"));
        Assertions.assertFalse(failure.toString().contains("secret"));
        Assertions.assertFalse(failure.toString().contains("/tmp/private"));
        Mockito.verify(runStateTxService, Mockito.times(1)).approveHumanTakeover(Mockito.any());
    }

    @Test
    void invalidTakeoverApprovalLoginFailsBeforeFetchAndReset() {
        CompletionFixture fixture = completionFixture();
        fixture.user().setUsername("legacy name");
        Mockito.when(gateCommitIdentityResolver.resolve(PROJECT_ID, "legacy name"))
                .thenThrow(new ValidationException("Approval username is invalid for a Git commit identity"));

        Assertions.assertThrows(ValidationException.class,
                () -> service.completeTakeover(fixture.gateId(),
                        new CompleteTakeoverCommand(4L, "Continue", null, false,
                                TakeoverCompletionMode.APPROVE_AND_CONTINUE), fixture.user()));

        Mockito.verify(runBranchSyncService, Mockito.never()).fetchBranch(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(runBranchSyncService, Mockito.never()).resetWorkBranchToCommit(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(gateApproveCommitService, Mockito.never()).commitApproveRepositories(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        ArgumentCaptor<String> events = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Map<String, Object>> payloads = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(auditTxService, Mockito.times(2)).appendAudit(
                Mockito.eq(fixture.runId()), Mockito.eq(fixture.executionId()), Mockito.eq(fixture.gateId()),
                events.capture(), Mockito.eq(ActorType.HUMAN), Mockito.eq("flow-configurator"), payloads.capture());
        Assertions.assertEquals(List.of(AuditEvent.HUMAN_TAKEOVER_CONTINUE_REQUESTED,
                AuditEvent.HUMAN_TAKEOVER_VALIDATION_FAILED), events.getAllValues());
        Assertions.assertEquals("takeover_approval_identity_invalid", payloads.getAllValues().get(1).get("error_code"));
        Assertions.assertEquals("approval_identity", payloads.getAllValues().get(1).get("error_category"));
    }

    private CompletionFixture completionFixture() {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId).projectId(PROJECT_ID)
                .status(RunStatus.HUMAN_TAKEOVER)
                .targetBranch("main")
                .workBranch("run/" + runId)
                .baseHeadSha("abc123")
                .flowSnapshotJson("{}")
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .nodeId("review-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.TAKEOVER_IN_PROGRESS)
                .payloadJson("{\"takeover\":{\"origin_approval_phase\":\"AWAITING_ASSIGNEE_DECISION\"},\"takeover_branch\":\"run/" + runId + "\",\"takeover_base_head_sha\":\"abc123\",\"takeover_remote_name\":\"origin\"}")
                .resourceVersion(4L)
                .openedAt(Instant.parse("2026-06-27T10:00:00Z"))
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeId("review-change")
                .nodeKind("human_approval")
                .attemptNo(1)
                .status(NodeExecutionStatus.WAITING_GATE)
                .startedAt(Instant.parse("2026-06-27T09:00:00Z"))
                .build();
        NodeModel node = NodeModel.builder()
                .id("review-change")
                .allowedRoles(List.of(Role.FLOW_CONFIGURATOR.name()))
                .build();
        User user = User.builder()
                .id(UUID.randomUUID())
                .username("flow-configurator")
                .role(Role.FLOW_CONFIGURATOR)
                .roles(Set.of(Role.FLOW_CONFIGURATOR))
                .build();
        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run), Optional.of(run));
        Mockito.when(nodeExecutionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        Mockito.when(gateDecisionPolicyService.parseFlowSnapshot(run)).thenReturn(FlowModel.builder().build());
        Mockito.when(gateDecisionPolicyService.requireNode(Mockito.any(), Mockito.eq("review-change"))).thenReturn(node);
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("flow-configurator");
        return new CompletionFixture(runId, gateId, executionId, run, gate, execution, node, user);
    }

    private void stubSuccessfulFetch(CompletionFixture fixture, String remoteHeadSha) {
        Mockito.when(runBranchSyncService.fetchBranch(
                        Mockito.eq(fixture.run()), Mockito.any(RunRepositoryWorkspace.class),
                        Mockito.eq("origin"), Mockito.eq("run/" + fixture.runId())))
                .thenReturn(remoteHeadSha);
        Mockito.when(runBranchSyncService.isAncestor(
                        Mockito.eq(fixture.run()), Mockito.any(RunRepositoryWorkspace.class),
                        Mockito.eq("abc123"), Mockito.eq(remoteHeadSha)))
                .thenReturn(true);
    }

    private static Map<String, Object> completedRepository(
            String alias,
            String branch,
            String remoteName,
            String baseHeadSha,
            String remoteHeadSha
    ) {
        return Map.of(
                "alias", alias,
                "branch", branch,
                "remote_name", remoteName,
                "remote_ref", remoteName + "/" + branch,
                "takeover_base_head_sha", baseHeadSha,
                "remote_head_sha", remoteHeadSha,
                "final_remote_head_sha", remoteHeadSha
        );
    }

    private record CompletionFixture(
            UUID runId,
            UUID gateId,
            UUID executionId,
            RunEntity run,
            GateInstanceEntity gate,
            NodeExecutionEntity execution,
            NodeModel node,
            User user
    ) {}

    private static void assertNoTakeoverSessionMetadata(Map<String, Object> payload) {
        for (String key : List.of(
                "takeover_session_id",
                "takeover_branch",
                "takeover_base_head_sha",
                "takeover_repository_base_head_shas",
                "takeover_remote_name",
                "takeover_mode",
                "takeover_started_by",
                "takeover_started_at",
                "takeover_snapshot_commit_sha",
                "takeover_comment",
                "takeover_repositories",
                "takeover_run_scope_baseline",
                "takeover_completed_by",
                "takeover_completed_at",
                "takeover_completion_mode",
                "takeover_remote_head_sha",
                "takeover_completed_repositories",
                "takeover_complete_comment"
        )) {
            Assertions.assertFalse(payload.containsKey(key), () -> "stale takeover key: " + key);
        }
    }

    private static void assertNoTakeoverCompletionMetadata(Map<String, Object> payload) {
        for (String key : List.of(
                "takeover_completed_by",
                "takeover_completed_at",
                "takeover_completion_mode",
                "takeover_remote_head_sha",
                "takeover_completed_repositories",
                "takeover_complete_comment"
        )) {
            Assertions.assertFalse(payload.containsKey(key), () -> "stale takeover completion key: " + key);
        }
    }
}
