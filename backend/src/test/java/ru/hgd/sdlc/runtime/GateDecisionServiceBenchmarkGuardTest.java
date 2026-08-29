package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.GateTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.GateDecisionService;
import ru.hgd.sdlc.application.execution.service.HumanTakeoverService;
import ru.hgd.sdlc.application.execution.service.RevisitOrchestrationService;
import ru.hgd.sdlc.application.execution.support.GateApproveCommitService;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.GateStepSummaryBuilder;
import ru.hgd.sdlc.application.execution.support.GateSubmissionValidator;
import ru.hgd.sdlc.application.execution.support.GateTransitionService;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

class GateDecisionServiceBenchmarkGuardTest {

    @Test
    void approveGateRejectsManualApprovalForBenchmarkRun() {
        GateDecisionService service = newService();
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        GateInstanceEntity gate = benchmarkGate(gateId, runId);
        RunEntity run = benchmarkRun(runId);

        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.doNothing().when(gateDecisionPolicyService).validateApproveCommand(Mockito.any());
        Mockito.doNothing().when(gateDecisionPolicyService)
                .validateApproveGateState(Mockito.eq(gate), Mockito.any());

        ForbiddenException ex = Assertions.assertThrows(
                ForbiddenException.class,
                () -> service.approveGate(gateId, new ApproveGateCommand(0L, "Approve", List.of()), regularUser())
        );

        Assertions.assertEquals("Benchmark gates must be resolved from Benchmark Lab", ex.getMessage());
    }

    @Test
    void requestReworkRejectsManualReworkForBenchmarkRun() {
        GateDecisionService service = newService();
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        GateInstanceEntity gate = benchmarkGate(gateId, runId);
        RunEntity run = benchmarkRun(runId);

        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.doNothing().when(gateDecisionPolicyService).validateReworkCommand(Mockito.any());
        Mockito.doNothing().when(gateDecisionPolicyService)
                .validateReworkGateState(Mockito.eq(gate), Mockito.any());

        ForbiddenException ex = Assertions.assertThrows(
                ForbiddenException.class,
                () -> service.requestRework(gateId, new ReworkGateCommand(0L, "Rework", "Fix it", true, "new_session", List.of()), regularUser())
        );

        Assertions.assertEquals("Benchmark gates must be resolved from Benchmark Lab", ex.getMessage());
    }

    @Test
    void approveGateAllowsBenchmarkSystemUserPastBenchmarkGuard() {
        GateDecisionService service = newService();
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        GateInstanceEntity gate = benchmarkGate(gateId, runId);
        RunEntity run = benchmarkRun(runId);

        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.doNothing().when(gateDecisionPolicyService).validateApproveCommand(Mockito.any());
        Mockito.doNothing().when(gateDecisionPolicyService)
                .validateApproveGateState(Mockito.eq(gate), Mockito.any());
        FlowModel flowModel = FlowModel.builder()
                .nodes(List.of(NodeModel.builder().id("approval_node").type(NodeKind.HUMAN_APPROVAL).build()))
                .build();
        Mockito.when(gateDecisionPolicyService.parseFlowSnapshot(run)).thenReturn(flowModel);
        Mockito.when(gateDecisionPolicyService.requireNode(flowModel, "approval_node"))
                .thenReturn(NodeModel.builder().id("approval_node").type(NodeKind.HUMAN_APPROVAL).build());
        Mockito.doNothing().when(gateDecisionPolicyService)
                .enforceGateRole(Mockito.any(), Mockito.any());

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> service.approveGate(gateId, new ApproveGateCommand(0L, "Approve", List.of()), benchmarkSystemUser())
        );

        Assertions.assertTrue(ex.getMessage().startsWith("Gate execution not found:"));
    }

    private GateDecisionService newService() {
        gateRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        GateTxService gateTxService = Mockito.mock(GateTxService.class);
        NodeExecutionTxService nodeExecutionTxService = Mockito.mock(NodeExecutionTxService.class);
        AuditTxService auditTxService = Mockito.mock(AuditTxService.class);
        IdentityPort identityPort = Mockito.mock(IdentityPort.class);
        Mockito.when(identityPort.resolveActorId(Mockito.any())).thenAnswer(invocation -> {
            User user = invocation.getArgument(0);
            return user == null ? "system" : user.getUsername();
        });
        gateDecisionPolicyService = Mockito.mock(GateDecisionPolicyService.class);
        GateApproveCommitService gateApproveCommitService = Mockito.mock(GateApproveCommitService.class);
        GateTransitionService gateTransitionService = Mockito.mock(GateTransitionService.class);
        RevisitOrchestrationService revisitOrchestrationService = Mockito.mock(RevisitOrchestrationService.class);
        HumanTakeoverService humanTakeoverService = Mockito.mock(HumanTakeoverService.class);

        return new GateDecisionService(
                runRepository,
                nodeExecutionRepository,
                gateRepository,
                gateTxService,
                Mockito.mock(RunStateTxService.class),
                nodeExecutionTxService,
                auditTxService,
                identityPort,
                new JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper()),
                Mockito.mock(GateStepSummaryBuilder.class),
                Mockito.mock(GateSubmissionValidator.class),
                gateDecisionPolicyService,
                gateApproveCommitService,
                gateTransitionService,
                revisitOrchestrationService,
                humanTakeoverService,
                new RunWorkflowLockService()
        );
    }

    private static GateInstanceEntity benchmarkGate(UUID gateId, UUID runId) {
        return GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(UUID.randomUUID())
                .nodeId("approval_node")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_DECISION)
                .openedAt(Instant.now())
                .resourceVersion(0L)
                .build();
    }

    private static RunEntity benchmarkRun(UUID runId) {
        return RunEntity.builder()
                .id(runId)
                .flowCanonicalName("benchmark:" + runId + ":a")
                .build();
    }

    private static User regularUser() {
        return User.builder()
                .id(UUID.randomUUID())
                .username("tech-approver")
                .displayName("Tech Approver")
                .role(Role.TECH_APPROVER)
                .roles(Set.of(Role.TECH_APPROVER))
                .passwordHash("x")
                .enabled(true)
                .createdAt(Instant.now())
                .build();
    }

    private static User benchmarkSystemUser() {
        return User.builder()
                .id(UUID.randomUUID())
                .username("benchmark-system")
                .displayName("Benchmark System")
                .role(Role.ADMIN)
                .roles(Set.of(Role.ADMIN))
                .passwordHash("x")
                .enabled(true)
                .createdAt(Instant.now())
                .build();
    }

    private ExecutionGateInstanceRepository gateRepository;
    private ExecutionRunRepository runRepository;
    private GateDecisionPolicyService gateDecisionPolicyService;
}
