package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.executor.HumanApprovalNodeExecutor;
import ru.hgd.sdlc.application.catalog.workflow.result.HandlerConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.GateTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.PublishPipelineTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.support.GatePayloadBuilder;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

class HumanApprovalNodeExecutorTest {

    @Test
    void nodeKindIsHumanApproval() {
        Assertions.assertEquals("human_approval", new HumanApprovalNodeExecutor().nodeKind());
    }

    @Test
    void executeOpensApprovalGateAndReturnsFalse() {
        RunStepService stepService = Mockito.mock(RunStepService.class);
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .status(RunStatus.RUNNING)
                .build();
        NodeModel node = NodeModel.builder()
                .id("review-node")
                .title("Review")
                .nodeKind("human_approval")
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(run.getId())
                .nodeId("review-node")
                .nodeKind("human_approval")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();

        // gate opened → returns false (loop pauses)
        Mockito.when(stepService.skipOrOpenGate(
                run, node, execution, GateKind.HUMAN_APPROVAL, GateStatus.AWAITING_ASSIGNEE_DECISION
        )).thenReturn(false);

        boolean result = new HumanApprovalNodeExecutor().execute(stepService, run, node, execution);

        Assertions.assertFalse(result);
        Mockito.verify(stepService).skipOrOpenGate(
                run, node, execution, GateKind.HUMAN_APPROVAL, GateStatus.AWAITING_ASSIGNEE_DECISION
        );
    }

    @Test
    void executeReturnsTrueWhenGateIsSkipped() {
        RunStepService stepService = Mockito.mock(RunStepService.class);
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .status(RunStatus.RUNNING)
                .gateMode(RunGateMode.SKIP_ALL_GATES)
                .build();
        NodeModel node = NodeModel.builder()
                .id("review-node")
                .nodeKind("human_approval")
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .startedAt(Instant.now())
                .build();

        // gate skipped → returns true (loop continues)
        Mockito.when(stepService.skipOrOpenGate(
                run, node, execution, GateKind.HUMAN_APPROVAL, GateStatus.AWAITING_ASSIGNEE_DECISION
        )).thenReturn(true);

        boolean result = new HumanApprovalNodeExecutor().execute(stepService, run, node, execution);

        Assertions.assertTrue(result);
    }

    @ParameterizedTest
    @CsvSource({
            "REQUIRE_ALL_GATES, PRODUCT_OWNER, false",
            "REQUIRE_ALL_GATES, TEAM_MEMBER, false",
            "SKIP_ALL_GATES, PRODUCT_OWNER, true",
            "SKIP_ALL_GATES, TEAM_MEMBER, true",
            "REQUIRE_PO_GATES_ONLY, PRODUCT_OWNER, false",
            "REQUIRE_PO_GATES_ONLY, TEAM_MEMBER, true"
    })
    void gateModeControlsGateAndAutomaticTransition(RunGateMode mode, String role, boolean skip) {
        var audit = Mockito.mock(AuditTxService.class);
        var gates = Mockito.mock(GateTxService.class);
        RunGateOrchestrationService service = orchestrationService(audit, gates);
        RunStepService stepService = Mockito.mock(RunStepService.class);
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .launchParamsJson("{\"human_approval_contract\":\"role_review_v1\"}")
                .gateMode(mode)
                .build();
        NodeModel node = NodeModel.builder()
                .id("gate-node")
                .nodeKind("human_approval")
                .assignee(role)
                .handlers(Map.of("on_approve", HandlerConfig.builder().transition("complete").build()))
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(run.getId())
                .build();

        boolean skipped = service.skipOrOpenGate(
                stepService, run, node, execution, GateKind.HUMAN_APPROVAL, GateStatus.AWAITING_ASSIGNEE_DECISION
        );

        Assertions.assertEquals(skip, skipped);
        if (skip) {
            Mockito.verify(audit).appendAudit(Mockito.eq(run.getId()), Mockito.eq(execution.getId()),
                    Mockito.isNull(), Mockito.eq("gate_auto_skipped"),
                    Mockito.eq(ru.hgd.sdlc.domain.execution.ActorType.SYSTEM), Mockito.eq("runtime"), Mockito.any());
            Mockito.verify(stepService).applyTransition(run, execution, null, "complete", "auto_on_approve");
            Mockito.verifyNoInteractions(gates);
        } else {
            Mockito.verify(gates).openGate(run.getId(), execution.getId(), node.getId(),
                    GateKind.HUMAN_APPROVAL, GateStatus.AWAITING_ASSIGNEE_DECISION, role, "{}");
            Mockito.verifyNoInteractions(audit, stepService);
        }
    }

    @Test
    void oldRunThatHasNotReachedGateIsRejectedEvenWhenGatesAreSkipped() {
        RunEntity run = RunEntity.builder().id(UUID.randomUUID())
                .launchParamsJson("{}").gateMode(RunGateMode.SKIP_ALL_GATES).build();
        Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ValidationException.class,
                () -> orchestrationService().skipOrOpenGate(Mockito.mock(RunStepService.class), run,
                        NodeModel.builder().id("review").nodeKind("human_approval").build(),
                        NodeExecutionEntity.builder().id(UUID.randomUUID()).build(),
                        GateKind.HUMAN_APPROVAL, GateStatus.AWAITING_ASSIGNEE_DECISION));
    }

    @Test
    void onlyNewLaunchSnapshotConstructorWritesContractMarker() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var snapshot = new ru.hgd.sdlc.application.execution.support.RunLaunchSnapshot("Feature", "isolated", "local",
                "require_all_gates", false, Map.of(), List.of(), List.of(), null, Map.of(), Map.of(), null);
        Assertions.assertEquals("role_review_v1", mapper.readTree(mapper.writeValueAsString(snapshot))
                .path("human_approval_contract").asText());
        var legacy = mapper.readValue("{}", ru.hgd.sdlc.application.execution.support.RunLaunchSnapshot.class);
        Assertions.assertNull(legacy.humanApprovalContract());
    }

    private RunGateOrchestrationService orchestrationService() {
        return orchestrationService(Mockito.mock(AuditTxService.class), Mockito.mock(GateTxService.class));
    }

    private RunGateOrchestrationService orchestrationService(AuditTxService auditTxService, GateTxService gateTxService) {
        NodeExecutionTxService nodeExecutionTxService = Mockito.mock(NodeExecutionTxService.class);
        RunStateTxService runStateTxService = Mockito.mock(RunStateTxService.class);
        PublishPipelineTxService publishPipelineTxService = Mockito.mock(PublishPipelineTxService.class);
        RunPublishService runPublishService = Mockito.mock(RunPublishService.class);
        JsonPayloads jsonPayloads = new JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper());
        GatePayloadBuilder gatePayloadBuilder = Mockito.mock(GatePayloadBuilder.class);
        Mockito.when(gatePayloadBuilder.buildGatePayload(Mockito.any(), Mockito.any(), Mockito.any())).thenReturn("{}");
        ExecutionAuditEventRepository auditEventRepository = Mockito.mock(ExecutionAuditEventRepository.class);
        com.fasterxml.jackson.databind.ObjectMapper objectMapper = new com.fasterxml.jackson.databind.ObjectMapper();
        return new RunGateOrchestrationService(
                gateTxService,
                nodeExecutionTxService,
                runStateTxService,
                publishPipelineTxService,
                runPublishService,
                auditTxService,
                jsonPayloads,
                gatePayloadBuilder,
                auditEventRepository,
                objectMapper,
                Mockito.mock(ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort.class)
        , new ru.hgd.sdlc.application.execution.support.HumanApprovalContract(new ru.hgd.sdlc.application.execution.support.JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper())));
    }
}
