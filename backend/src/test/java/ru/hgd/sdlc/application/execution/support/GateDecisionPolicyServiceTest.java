package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.UUID;

class GateDecisionPolicyServiceTest {

    private ExecutionNodeExecutionRepository nodeExecutionRepository;
    private GateDecisionPolicyService service;

    @BeforeEach
    void setUp() {
        nodeExecutionRepository = Mockito.mock(ExecutionNodeExecutionRepository.class);
        service = new GateDecisionPolicyService(new ObjectMapper(), nodeExecutionRepository);
    }

    @Test
    void artifactCommentsRequireKeepChangesAndLateCommentsUpgradeEffectivePolicy() {
        var artifact = ru.hgd.sdlc.domain.execution.GateReviewCommentEntity.builder()
                .contextType("RUN_ARTIFACT").artifactPath(".hgsdlc/report.md")
                .artifactContentSha256("a".repeat(64)).build();
        var initial = new ReworkGateCommand(1L, "comment", "instruction", false,
                "new_session", List.of(), true);
        Assertions.assertThrows(ValidationException.class,
                () -> service.requireKeepChangesForFileComments(initial, List.of(artifact)));
        var effective = service.keepChangesForFileComments(initial, List.of(artifact));
        Assertions.assertTrue(effective.keepChanges());
        Assertions.assertFalse(initial.keepChanges());
        Assertions.assertEquals(initial.instruction(), effective.instruction());
        Assertions.assertEquals(initial.reviewCommentsIncluded(), effective.reviewCommentsIncluded());
        Assertions.assertSame(initial, service.keepChangesForFileComments(initial, List.of()));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = ru.hgd.sdlc.domain.execution.GateStatus.class,
            names = {"AWAITING_ASSIGNEE_DECISION", "AWAITING_FINAL_ASSIGNEE_DECISION"})
    void initialAndFinalPhasesAllowDecisionAndTakeover(ru.hgd.sdlc.domain.execution.GateStatus phase) {
        var gate = ru.hgd.sdlc.domain.execution.GateInstanceEntity.builder()
                .gateKind(ru.hgd.sdlc.domain.execution.GateKind.HUMAN_APPROVAL).status(phase).resourceVersion(1L).build();
        Assertions.assertDoesNotThrow(() -> service.validateApproveGateState(gate, 1L));
        Assertions.assertDoesNotThrow(() -> service.validateReworkGateState(gate, 1L));
        Assertions.assertDoesNotThrow(() -> service.validateStartTakeoverGateState(gate, 1L));
    }

    @Test
    void approvalRoleUsesExactNewAssigneeAndRejectsLegacyRoles() {
        var qa = User.builder().id(UUID.randomUUID()).enabled(true)
                .teamRole(ru.hgd.sdlc.domain.auth.TeamRole.QA).build();
        var node = NodeModel.builder().nodeKind("human_approval").assignee("QA").build();
        Assertions.assertDoesNotThrow(() -> service.enforceGateRole(node, qa));
        node.setAssignee("TEAM_MEMBER");
        Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ForbiddenException.class, () -> service.enforceGateRole(node, qa));
        node.setAllowedRoles(List.of("QA"));
        Assertions.assertThrows(ValidationException.class, () -> service.enforceGateRole(node, qa));
    }

    @Test
    void activeReviewAndLegacyPhaseRejectDirectDecisions() {
        for (var phase : List.of(ru.hgd.sdlc.domain.execution.GateStatus.REVIEW_IN_PROGRESS,
                ru.hgd.sdlc.domain.execution.GateStatus.AWAITING_DECISION)) {
            var gate = ru.hgd.sdlc.domain.execution.GateInstanceEntity.builder()
                    .gateKind(ru.hgd.sdlc.domain.execution.GateKind.HUMAN_APPROVAL).status(phase).resourceVersion(1L).build();
            Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ConflictException.class,
                    () -> service.validateApproveGateState(gate, 1L));
            Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ConflictException.class,
                    () -> service.validateReworkGateState(gate, 1L));
            Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ConflictException.class,
                    () -> service.validateStartTakeoverGateState(gate, 1L));
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = TeamRole.class,
            names = {"TEAM_MEMBER", "DEV", "QA", "SA"})
    void inputWithoutAllowedRolesAllowsGeneralTeamRoles(TeamRole role) {
        var user = User.builder().enabled(true).teamRole(role).build();
        var node = NodeModel.builder().nodeKind("human_input").build();

        Assertions.assertDoesNotThrow(() -> service.enforceGateRole(node, user));
        Assertions.assertDoesNotThrow(() -> service.enforceGateReadRole(node, user));

        node.setAllowedRoles(List.of());
        Assertions.assertDoesNotThrow(() -> service.enforceGateRole(node, user));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = TeamRole.class,
            names = {"TEAM_MEMBER", "DEV", "QA", "SA"})
    void explicitInputAllowedRolesStillRestrictGeneralTeamRoles(TeamRole role) {
        var user = User.builder().enabled(true).teamRole(role).build();
        var node = NodeModel.builder().nodeKind("human_input")
                .allowedRoles(List.of("PRODUCT_OWNER")).build();

        Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ForbiddenException.class,
                () -> service.enforceGateRole(node, user));
        Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ForbiddenException.class,
                () -> service.enforceGateReadRole(node, user));
    }

    @Test
    void inputWithoutAllowedRolesStillRejectsProductOwner() {
        var user = User.builder().enabled(true).teamRole(TeamRole.PRODUCT_OWNER).build();
        var node = NodeModel.builder().nodeKind("human_input").build();

        Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ForbiddenException.class,
                () -> service.enforceGateRole(node, user));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = TeamRole.class,
            names = {"TEAM_MEMBER", "DEV", "QA", "SA"})
    void approvalWithoutAssigneeAllowsGeneralTeamRoles(TeamRole role) {
        var user = User.builder().enabled(true).teamRole(role).build();
        var node = NodeModel.builder().nodeKind("human_approval").build();

        Assertions.assertDoesNotThrow(() -> service.enforceGateRole(node, user));
        node.setAssignee("TEAM_MEMBER");
        if (role == TeamRole.TEAM_MEMBER) {
            Assertions.assertDoesNotThrow(() -> service.enforceGateRole(node, user));
        } else {
            Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ForbiddenException.class,
                    () -> service.enforceGateRole(node, user));
        }
    }

    @Test
    void resolveReworkPlanRejectsCodexResumeWithoutStoredSessionId() {
        FlowModel flowModel = FlowModel.builder()
                .codingAgent("codex")
                .nodes(List.of(NodeModel.builder().id("ai-node").nodeKind("ai").build()))
                .build();
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .build();
        ReworkGateCommand command = new ReworkGateCommand(1L, "comment", "instruction", true, "resume_previous_session", List.of());

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> service.resolveReworkPlan(run, flowModel, "ai-node", command)
        );

        Assertions.assertTrue(ex.getMessage().contains("no previous AI session exists"));
    }

    @Test
    void resolveReworkPlanRejectsNonCodexResumeWithoutStoredSessionId() {
        FlowModel flowModel = FlowModel.builder()
                .codingAgent("claude")
                .nodes(List.of(NodeModel.builder().id("ai-node").nodeKind("ai").build()))
                .build();
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .build();
        ReworkGateCommand command = new ReworkGateCommand(1L, "comment", "instruction", true, "resume_previous_session", List.of());

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> service.resolveReworkPlan(run, flowModel, "ai-node", command)
        );

        Assertions.assertTrue(ex.getMessage().contains("no previous AI session exists"));
    }

    @Test
    void enforceGateRoleAllowsGlobalAdminForDefaultTeamMemberGate() {
        NodeModel node = NodeModel.builder()
                .id("review-node")
                .nodeKind("human_approval")
                .build();
        User admin = User.builder()
                .id(UUID.randomUUID())
                .username("admin")
                .displayName("Admin")
                .globalRole(GlobalRole.ADMIN)
                .passwordHash("test")
                .enabled(true)
                .createdAt(java.time.Instant.now())
                .build();

        Assertions.assertDoesNotThrow(() -> service.enforceGateRole(node, admin));
    }

    @Test
    void enforceGateRoleAllowsFlowConfiguratorPlatformOperator() {
        NodeModel node = NodeModel.builder()
                .id("review-node")
                .nodeKind("human_approval")
                .build();
        User flowConfigurator = User.builder()
                .id(UUID.randomUUID())
                .username("flow-configurator")
                .displayName("Flow Configurator")
                .globalRole(GlobalRole.FLOW_CONFIGURATOR)
                .passwordHash("test")
                .enabled(true)
                .createdAt(java.time.Instant.now())
                .build();

        Assertions.assertDoesNotThrow(() -> service.enforceGateRole(node, flowConfigurator));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {
            "valid", "run-status", "current-node", "gate-run", "execution-run", "execution-node", "execution-status", "approval-kind"
    })
    void currentExecutionRequiresTheSameWaitingRunNodeAndApprovalKind(String scenario) {
        var run = RunEntity.builder().id(UUID.randomUUID())
                .status(RunStatus.WAITING_GATE).currentNodeId("review").build();
        var gate = GateInstanceEntity.builder().runId(run.getId()).nodeId("review")
                .gateKind(GateKind.HUMAN_APPROVAL).build();
        var execution = NodeExecutionEntity.builder().runId(run.getId()).nodeId("review")
                .nodeKind("human_approval").status(NodeExecutionStatus.WAITING_GATE).build();
        switch (scenario) {
            case "run-status" -> run.setStatus(RunStatus.RUNNING);
            case "current-node" -> run.setCurrentNodeId("other");
            case "gate-run" -> gate.setRunId(UUID.randomUUID());
            case "execution-run" -> execution.setRunId(UUID.randomUUID());
            case "execution-node" -> execution.setNodeId("other");
            case "execution-status" -> execution.setStatus(NodeExecutionStatus.SUCCEEDED);
            case "approval-kind" -> execution.setNodeKind("human_input");
            default -> { }
        }
        if ("valid".equals(scenario)) {
            Assertions.assertDoesNotThrow(() -> service.requireCurrentExecution(run, gate, execution));
        } else {
            Assertions.assertThrows(ConflictException.class,
                    () -> service.requireCurrentExecution(run, gate, execution));
        }
    }

    @Test
    void inputExecutionKeepsExistingKindBehavior() {
        var run = RunEntity.builder().id(UUID.randomUUID())
                .status(RunStatus.WAITING_GATE).currentNodeId("input").build();
        var gate = GateInstanceEntity.builder().runId(run.getId()).nodeId("input")
                .gateKind(GateKind.HUMAN_INPUT).build();
        var execution = NodeExecutionEntity.builder().runId(run.getId()).nodeId("input")
                .status(NodeExecutionStatus.WAITING_GATE).build();
        Assertions.assertDoesNotThrow(() -> service.requireCurrentExecution(run, gate, execution));
    }
}
