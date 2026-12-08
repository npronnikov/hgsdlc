package ru.hgd.sdlc.application.execution.service;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.executor.HumanInputNodeExecutor;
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

class HumanInputNodeExecutorTest {

    @Test
    void nodeKindIsHumanInput() {
        Assertions.assertEquals("human_input", new HumanInputNodeExecutor().nodeKind());
    }

    @Test
    void executeOpensInputGateAndReturnsFalse() {
        RunStepService stepService = Mockito.mock(RunStepService.class);
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .status(RunStatus.RUNNING)
                .build();
        NodeModel node = NodeModel.builder()
                .id("input-node")
                .title("Collect Input")
                .nodeKind("human_input")
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(run.getId())
                .nodeId("input-node")
                .nodeKind("human_input")
                .attemptNo(1)
                .status(NodeExecutionStatus.RUNNING)
                .startedAt(Instant.now())
                .build();

        Mockito.when(stepService.skipOrOpenGate(
                run, node, execution, GateKind.HUMAN_INPUT, GateStatus.AWAITING_INPUT
        )).thenReturn(false);

        boolean result = new HumanInputNodeExecutor().execute(stepService, run, node, execution);

        Assertions.assertFalse(result);
        Mockito.verify(stepService).skipOrOpenGate(
                run, node, execution, GateKind.HUMAN_INPUT, GateStatus.AWAITING_INPUT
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
                .id("input-node")
                .nodeKind("human_input")
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .startedAt(Instant.now())
                .build();

        Mockito.when(stepService.skipOrOpenGate(
                run, node, execution, GateKind.HUMAN_INPUT, GateStatus.AWAITING_INPUT
        )).thenReturn(true);

        boolean result = new HumanInputNodeExecutor().execute(stepService, run, node, execution);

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
                .nodeKind("human_input")
                .allowedRoles(List.of(role))
                .handlers(Map.of("on_submit", HandlerConfig.builder().transition("complete").build()))
                .build();
        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(run.getId())
                .build();

        boolean skipped = service.skipOrOpenGate(
                stepService, run, node, execution, GateKind.HUMAN_INPUT, GateStatus.AWAITING_INPUT
        );

        Assertions.assertEquals(skip, skipped);
        if (skip) {
            Mockito.verify(audit).appendAudit(Mockito.eq(run.getId()), Mockito.eq(execution.getId()),
                    Mockito.isNull(), Mockito.eq("gate_auto_skipped"),
                    Mockito.eq(ru.hgd.sdlc.domain.execution.ActorType.SYSTEM), Mockito.eq("runtime"), Mockito.any());
            Mockito.verify(stepService).applyTransition(run, execution, null, "complete", "auto_on_submit");
            Mockito.verifyNoInteractions(gates);
        } else {
            Mockito.verify(gates).openGate(run.getId(), execution.getId(), node.getId(),
                    GateKind.HUMAN_INPUT, GateStatus.AWAITING_INPUT, role, "{}");
            Mockito.verifyNoInteractions(audit, stepService);
        }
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
