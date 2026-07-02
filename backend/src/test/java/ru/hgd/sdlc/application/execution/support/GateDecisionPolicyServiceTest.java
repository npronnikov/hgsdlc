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
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.RunEntity;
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
    void resolveReworkPlanAllowsCodexResumeWithoutStoredSessionId() {
        FlowModel flowModel = FlowModel.builder()
                .codingAgent("codex")
                .nodes(List.of(NodeModel.builder().id("ai-node").nodeKind("ai").build()))
                .build();
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .build();
        ReworkGateCommand command = new ReworkGateCommand(1L, "comment", "instruction", true, "resume_previous_session", List.of());

        GateDecisionPolicyService.ReworkPlan plan = service.resolveReworkPlan(run, flowModel, "ai-node", command);

        Assertions.assertEquals("resume_previous_session", plan.sessionPolicyEffective().apiValue());
        Mockito.verify(nodeExecutionRepository, Mockito.never())
                .findFirstByRunIdAndNodeIdAndStatusAndAgentSessionIdIsNotNullOrderByAttemptNoDesc(
                        Mockito.any(),
                        Mockito.anyString(),
                        Mockito.any()
                );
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
}
