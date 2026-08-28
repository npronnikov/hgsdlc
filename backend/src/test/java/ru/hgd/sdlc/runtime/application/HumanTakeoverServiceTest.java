package ru.hgd.sdlc.runtime.application;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.GateTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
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
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.GateApproveCommitService;
import ru.hgd.sdlc.application.execution.support.GateStepSummaryBuilder;
import ru.hgd.sdlc.application.execution.support.GateTransitionService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunScopeSnapshotService;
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

class HumanTakeoverServiceTest {

    private ExecutionRunRepository runRepository;
    private ExecutionGateInstanceRepository gateRepository;
    private ExecutionNodeExecutionRepository nodeExecutionRepository;
    private GateDecisionPolicyService gateDecisionPolicyService;
    private RunBranchSyncService runBranchSyncService;
    private RunStateTxService runStateTxService;
    private GateTxService gateTxService;
    private NodeExecutionTxService nodeExecutionTxService;
    private GateApproveCommitService gateApproveCommitService;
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
        runStateTxService = Mockito.mock(RunStateTxService.class);
        gateTxService = Mockito.mock(GateTxService.class);
        nodeExecutionTxService = Mockito.mock(NodeExecutionTxService.class);
        gateApproveCommitService = Mockito.mock(GateApproveCommitService.class);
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
                gateTxService,
                nodeExecutionTxService,
                gateApproveCommitService,
                gateStepSummaryBuilder,
                gateTransitionService,
                auditTxService,
                new JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper()),
                runRepositoryWorkspaceService,
                runScopeSnapshotService,
                identityPort,
                clockPort
        );
    }

    @Test
    void startTakeoverPersistsTakeoverMetadataAndTransitionsRun() {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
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
                .status(GateStatus.AWAITING_DECISION)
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
        Mockito.when(runBranchSyncService.createHandoffSnapshotCommitIfNeeded(
                        Mockito.eq(run),
                        Mockito.any(RunRepositoryWorkspace.class),
                        Mockito.eq(gate),
                        Mockito.eq("Take over"),
                        Mockito.eq("flow-configurator")))
                .thenReturn("abc123");
        Mockito.when(runBranchSyncService.resolveHead(Mockito.eq(run), Mockito.any(RunRepositoryWorkspace.class)))
                .thenReturn("def456");
        Mockito.when(runScopeSnapshotService.listRunScopeChanges(run)).thenReturn(List.of(
                new RunScopeChangeEntry("nodes/review-change/attempt-1/report.md", "present", 12L, "checksum-before")
        ));
        GateInstanceEntity takeoverGate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .nodeId("review-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.TAKEOVER_IN_PROGRESS)
                .resourceVersion(4L)
                .openedAt(gate.getOpenedAt())
                .build();
        Mockito.when(gateTxService.startTakeover(Mockito.eq(runId), Mockito.eq(gateId), Mockito.eq(executionId), Mockito.any()))
                .thenReturn(takeoverGate);

        GateActionResult result = service.startTakeover(gateId, new StartTakeoverCommand(3L, "Take over", "local"), user);

        Assertions.assertEquals(GateStatus.TAKEOVER_IN_PROGRESS, result.gate().getStatus());
        Mockito.verify(runStateTxService).startHumanTakeover(runId);
        ArgumentCaptor<Map<String, Object>> payloadCaptor = ArgumentCaptor.forClass(Map.class);
        Mockito.verify(gateTxService).startTakeover(Mockito.eq(runId), Mockito.eq(gateId), Mockito.eq(executionId), payloadCaptor.capture());
        Map<String, Object> payload = payloadCaptor.getValue();
        Assertions.assertEquals(run.getWorkBranch(), payload.get("takeover_branch"));
        Assertions.assertEquals("def456", payload.get("takeover_base_head_sha"));
        Assertions.assertEquals("origin", payload.get("takeover_remote_name"));
        Assertions.assertEquals("local", payload.get("takeover_mode"));
        Assertions.assertEquals("flow-configurator", payload.get("takeover_started_by"));
        Assertions.assertEquals("abc123", payload.get("takeover_snapshot_commit_sha"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> baseline = (List<Map<String, Object>>) payload.get("takeover_run_scope_baseline");
        Assertions.assertEquals(1, baseline.size());
        Assertions.assertEquals("nodes/review-change/attempt-1/report.md", baseline.getFirst().get("path"));
        Assertions.assertEquals("checksum-before", baseline.getFirst().get("checksum"));
        Mockito.verify(runBranchSyncService, Mockito.never()).pushWorkBranch(Mockito.any(), Mockito.any());
    }

    @Test
    void startTakeoverUsesRunRepositoryWorkspaces() {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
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
                .status(GateStatus.AWAITING_DECISION)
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
        Mockito.when(runBranchSyncService.createHandoffSnapshotCommitIfNeeded(run, back, gate, "Take over", "flow-configurator"))
                .thenReturn("back-snapshot");
        Mockito.when(runBranchSyncService.resolveHead(run, back)).thenReturn("back-head");
        Mockito.when(runBranchSyncService.resolveHead(run, front)).thenReturn("front-head");
        Mockito.when(gateTxService.startTakeover(Mockito.eq(runId), Mockito.eq(gateId), Mockito.eq(executionId), Mockito.any()))
                .thenReturn(GateInstanceEntity.builder()
                        .id(gateId)
                        .runId(runId)
                        .nodeExecutionId(executionId)
                        .nodeId("review-change")
                        .gateKind(GateKind.HUMAN_APPROVAL)
                        .status(GateStatus.TAKEOVER_IN_PROGRESS)
                        .resourceVersion(4L)
                        .openedAt(gate.getOpenedAt())
                        .build());

        service.startTakeover(gateId, new StartTakeoverCommand(3L, "Take over", "local"), user);

        Mockito.verify(runBranchSyncService).ensureOnWorkBranch(run, back);
        Mockito.verify(runBranchSyncService).ensureOnWorkBranch(run, front);
        Mockito.verify(runBranchSyncService).configureLocalGitIdentity(run, back);
        Mockito.verify(runBranchSyncService).configureLocalGitIdentity(run, front);
        Mockito.verify(runBranchSyncService).createHandoffSnapshotCommitIfNeeded(run, back, gate, "Take over", "flow-configurator");
        Mockito.verify(runBranchSyncService).createHandoffSnapshotCommitIfNeeded(run, front, gate, "Take over", "flow-configurator");
        Mockito.verify(runBranchSyncService, Mockito.never()).ensureOnWorkBranch(run);
    }

    @Test
    void completeTakeoverRejectsUnchangedRemoteHeadBeforeMutatingState() {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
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
                .payloadJson("{\"takeover_branch\":\"run/" + runId + "\",\"takeover_base_head_sha\":\"abc123\",\"takeover_remote_name\":\"origin\"}")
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

        Assertions.assertThrows(
                ConflictException.class,
                () -> service.completeTakeover(gateId, new CompleteTakeoverCommand(4L, "Continue", null, false, TakeoverCompletionMode.APPROVE_AND_CONTINUE), user)
        );

        Mockito.verify(runStateTxService, Mockito.never()).completeHumanTakeover(Mockito.eq(runId), Mockito.anyBoolean());
        Mockito.verify(gateTxService, Mockito.never()).completeTakeover(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean());
    }

    @Test
    void completeTakeoverFailsWhenSelectedRepositoryMetadataIsMissingFromPayload() {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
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
        Mockito.verify(gateTxService, Mockito.never()).completeTakeover(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.anyBoolean());
    }

    @Test
    void completeTakeoverLocalModeDoesNotFetchRemoteBranch() {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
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
                .payloadJson("{\"takeover_branch\":\"run/" + runId + "\",\"takeover_base_head_sha\":\"abc123\",\"takeover_remote_name\":\"origin\",\"takeover_mode\":\"local\"}")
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

        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate), Optional.of(completedGate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run), Optional.of(run));
        Mockito.when(nodeExecutionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        Mockito.when(gateDecisionPolicyService.parseFlowSnapshot(run)).thenReturn(FlowModel.builder().build());
        Mockito.when(gateDecisionPolicyService.requireNode(Mockito.any(), Mockito.eq("review-change"))).thenReturn(node);
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("flow-configurator");
        Mockito.when(clockPort.now()).thenReturn(Instant.parse("2026-06-27T10:20:00Z"));
        Mockito.when(gateStepSummaryBuilder.buildGateApproveStepSummary(node, execution, "Continue"))
                .thenReturn(Map.of("result", "approved"));
        Mockito.when(gateTxService.completeTakeover(Mockito.eq(runId), Mockito.eq(gateId), Mockito.eq(executionId), Mockito.any(), Mockito.anyBoolean()))
                .thenReturn(completedGate);

        service.completeTakeover(gateId, new CompleteTakeoverCommand(4L, "Continue", null, false, TakeoverCompletionMode.APPROVE_AND_CONTINUE), user);

        Mockito.verify(runBranchSyncService, Mockito.never()).fetchBranch(Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(runBranchSyncService, Mockito.never()).resetWorkBranchToCommit(Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(runStateTxService).completeHumanTakeover(runId, true);
    }

    @Test
    void completeTakeoverReturnToGateReturnsGateToAwaitingDecision() {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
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
                .payloadJson("{\"takeover_branch\":\"run/" + runId + "\",\"takeover_base_head_sha\":\"abc123\",\"takeover_remote_name\":\"origin\",\"takeover_mode\":\"local\"}")
                .resourceVersion(4L)
                .openedAt(Instant.parse("2026-06-27T10:00:00Z"))
                .build();
        GateInstanceEntity completedGate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(executionId)
                .nodeId("review-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_DECISION)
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

        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate), Optional.of(completedGate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run), Optional.of(run));
        Mockito.when(nodeExecutionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        Mockito.when(gateDecisionPolicyService.parseFlowSnapshot(run)).thenReturn(FlowModel.builder().build());
        Mockito.when(gateDecisionPolicyService.requireNode(Mockito.any(), Mockito.eq("review-change"))).thenReturn(node);
        Mockito.when(identityPort.resolveActorId(user)).thenReturn("flow-configurator");
        Mockito.when(clockPort.now()).thenReturn(Instant.parse("2026-06-27T10:20:00Z"));
        Mockito.when(gateTxService.completeTakeover(Mockito.eq(runId), Mockito.eq(gateId), Mockito.eq(executionId), Mockito.any(), Mockito.eq(false)))
                .thenReturn(completedGate);

        GateActionResult result = service.completeTakeover(gateId, new CompleteTakeoverCommand(4L, "Continue", null, false, TakeoverCompletionMode.RETURN_TO_GATE), user);

        Assertions.assertEquals(GateStatus.AWAITING_DECISION, result.gate().getStatus());
        Mockito.verify(gateApproveCommitService, Mockito.never()).commitApproveRepositories(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(nodeExecutionTxService, Mockito.never()).markNodeExecutionSucceeded(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(gateTransitionService, Mockito.never()).applyTransition(Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        Mockito.verify(runStateTxService).completeHumanTakeover(runId, false);
        ArgumentCaptor<String> eventCaptor = ArgumentCaptor.forClass(String.class);
        Mockito.verify(auditTxService, Mockito.times(2)).appendAudit(
                Mockito.eq(runId),
                Mockito.eq(executionId),
                Mockito.eq(gateId),
                eventCaptor.capture(),
                Mockito.eq(ActorType.HUMAN),
                Mockito.eq("flow-configurator"),
                Mockito.any()
        );
        Assertions.assertEquals(
                List.of(
                        AuditEvent.HUMAN_TAKEOVER_CONTINUE_REQUESTED,
                        AuditEvent.HUMAN_TAKEOVER_COMPLETED
                ),
                eventCaptor.getAllValues()
        );
        Mockito.verify(auditTxService, Mockito.never()).appendAudit(
                Mockito.any(), Mockito.any(), Mockito.any(),
                Mockito.eq("gate_approve_commit_created"),
                Mockito.any(), Mockito.any(), Mockito.any()
        );
    }

    @Test
    void completeTakeoverAllowsUnchangedRemoteHeadWithExplicitOverride() {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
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
                .payloadJson("{\"takeover_branch\":\"run/" + runId + "\",\"takeover_base_head_sha\":\"abc123\",\"takeover_remote_name\":\"origin\"}")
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

        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate), Optional.of(completedGate));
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
        Mockito.when(gateStepSummaryBuilder.buildGateApproveStepSummary(node, execution, "Continue"))
                .thenReturn(Map.of("result", "approved"));
        Mockito.when(gateTxService.completeTakeover(Mockito.eq(runId), Mockito.eq(gateId), Mockito.eq(executionId), Mockito.any(), Mockito.anyBoolean()))
                .thenReturn(completedGate);

        service.completeTakeover(gateId, new CompleteTakeoverCommand(4L, "Continue", null, true, TakeoverCompletionMode.APPROVE_AND_CONTINUE), user);

        Mockito.verify(runBranchSyncService).resetWorkBranchToCommit(
                Mockito.eq(run),
                Mockito.any(RunRepositoryWorkspace.class),
                Mockito.eq("run/" + runId),
                Mockito.eq("abc123"));
        Mockito.verify(runStateTxService).completeHumanTakeover(runId, true);
        Mockito.verify(gateTxService).completeTakeover(Mockito.eq(runId), Mockito.eq(gateId), Mockito.eq(executionId), Mockito.any(), Mockito.eq(true));
    }

    @Test
    void completeTakeoverAppendsContinueRequestedAndCompletedAuditEvents() {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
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
                .payloadJson("{\"takeover_branch\":\"run/" + runId + "\",\"takeover_base_head_sha\":\"abc123\",\"takeover_remote_name\":\"origin\"}")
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

        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate), Optional.of(completedGate));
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
                .thenReturn("def456");
        Mockito.when(runBranchSyncService.isAncestor(
                        Mockito.eq(run),
                        Mockito.any(RunRepositoryWorkspace.class),
                        Mockito.eq("abc123"),
                        Mockito.eq("def456")))
                .thenReturn(true);
        Mockito.when(gateStepSummaryBuilder.buildGateApproveStepSummary(node, execution, "Continue"))
                .thenReturn(Map.of("result", "approved"));
        Mockito.when(gateTxService.completeTakeover(Mockito.eq(runId), Mockito.eq(gateId), Mockito.eq(executionId), Mockito.any(), Mockito.anyBoolean()))
                .thenReturn(completedGate);

        service.completeTakeover(gateId, new CompleteTakeoverCommand(4L, "Continue", null, false, TakeoverCompletionMode.APPROVE_AND_CONTINUE), user);

        ArgumentCaptor<String> eventCaptor = ArgumentCaptor.forClass(String.class);
        Mockito.verify(auditTxService, Mockito.times(3)).appendAudit(
                Mockito.eq(runId),
                Mockito.eq(executionId),
                Mockito.eq(gateId),
                eventCaptor.capture(),
                Mockito.eq(ActorType.HUMAN),
                Mockito.eq("flow-configurator"),
                Mockito.any()
        );
        Assertions.assertEquals(
                List.of(
                        AuditEvent.HUMAN_TAKEOVER_CONTINUE_REQUESTED,
                        AuditEvent.GATE_APPROVED,
                        AuditEvent.HUMAN_TAKEOVER_COMPLETED
                ),
                eventCaptor.getAllValues()
        );
        Mockito.verify(auditTxService).appendAudit(
                Mockito.eq(runId),
                Mockito.eq(executionId),
                Mockito.eq(gateId),
                Mockito.eq("gate_approve_commit_created"),
                Mockito.eq(ActorType.SYSTEM),
                Mockito.eq("runtime"),
                Mockito.argThat((payload) -> payload != null
                        && payload.toString().contains("commit_sha")
                        && payload.toString().contains("repositories"))
        );
    }

    @Test
    void completeTakeoverAppendsValidationFailedAuditEventForConflict() {
        UUID runId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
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
                .payloadJson("{\"takeover_branch\":\"run/" + runId + "\",\"takeover_base_head_sha\":\"abc123\",\"takeover_remote_name\":\"origin\"}")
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

        Assertions.assertThrows(
                ConflictException.class,
                () -> service.completeTakeover(gateId, new CompleteTakeoverCommand(4L, "Continue", null, false, TakeoverCompletionMode.APPROVE_AND_CONTINUE), user)
        );

        ArgumentCaptor<String> eventCaptor = ArgumentCaptor.forClass(String.class);
        Mockito.verify(auditTxService, Mockito.times(2)).appendAudit(
                Mockito.eq(runId),
                Mockito.eq(executionId),
                Mockito.eq(gateId),
                eventCaptor.capture(),
                Mockito.eq(ActorType.HUMAN),
                Mockito.eq("flow-configurator"),
                Mockito.any()
        );
        Assertions.assertEquals(
                List.of(AuditEvent.HUMAN_TAKEOVER_CONTINUE_REQUESTED, AuditEvent.HUMAN_TAKEOVER_VALIDATION_FAILED),
                eventCaptor.getAllValues()
        );
    }
}
