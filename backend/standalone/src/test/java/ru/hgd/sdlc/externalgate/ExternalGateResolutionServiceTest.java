package ru.hgd.sdlc.externalgate;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.RevisitOrchestrationService;
import ru.hgd.sdlc.application.execution.service.RuntimeCommandService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.externalgate.port.out.SecretStorePort;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateProviderRegistry;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateResolutionService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateExchangeJournal;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateTerminalDecisionService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateTxService;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.ReworkSessionPolicy;
import ru.hgd.sdlc.domain.execution.RevisitDecision;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus;
import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Маршрутизация завершения внешнего гейта: on_success/on_rework (через revisit),
 * исчерпание цикла → implicit failure, техническая ошибка → failure_node_id.
 */
class ExternalGateResolutionServiceTest {

    private ExternalGateExecutionRepository executionRepository;
    private ExternalGateTxService txService;
    private AuditTxService auditTxService;
    private ExecutionRunRepository runRepository;
    private ExecutionNodeExecutionRepository nodeExecutionRepository;
    private RunStateTxService runStateTxService;
    private NodeExecutionTxService nodeExecutionTxService;
    private RevisitOrchestrationService revisitOrchestrationService;
    private RuntimeCommandService runtimeCommandService;
    private ExternalGateProviderPort provider;
    private ExternalHttpTransportPort transport;
    private ExternalGateResolutionService service;

    private final UUID runId = UUID.randomUUID();
    private final UUID nodeExecutionId = UUID.randomUUID();
    private final UUID executionId = UUID.randomUUID();
    private final UUID bindingId = UUID.randomUUID();

    private static final String FLOW_SNAPSHOT = """
            {
              "id": "f", "version": "1.0", "title": "t",
              "start_node_id": "N2NGate", "failure_node_id": "failed-terminal",
              "nodes": [
                {"id": "N2NGate", "title": "gate", "type": "external_gate", "execution_context": [],
                 "adapter": {"type": "jenkins"},
                 "on_success": {"transition": "deploy"},
                 "on_rework": {"transition": "coding-agent", "max_loop_count": 2,
                               "keep_changes": true, "session_policy": "resume_previous_session"},
                 "on_timeout": {"transition": "failed-terminal"}},
                {"id": "deploy", "title": "d", "type": "terminal", "execution_context": []},
                {"id": "failed-terminal", "title": "f", "type": "terminal", "execution_context": []}
              ]
            }
            """;

    @BeforeEach
    void setUp() {
        executionRepository = mock(ExternalGateExecutionRepository.class);
        auditTxService = mock(AuditTxService.class);
        @SuppressWarnings("unused")
        var bindingRepository = mock(RunExternalGateBindingRepository.class);
        RunExternalGateBindingRepository bindingRepo = mock(RunExternalGateBindingRepository.class);
        var adapterConfigRepository = mock(ExternalAdapterConfigRepository.class);
        var secretStore = mock(SecretStorePort.class);
        txService = mock(ExternalGateTxService.class);
        runRepository = mock(ExecutionRunRepository.class);
        nodeExecutionRepository = mock(ExecutionNodeExecutionRepository.class);
        runStateTxService = mock(RunStateTxService.class);
        nodeExecutionTxService = mock(NodeExecutionTxService.class);
        revisitOrchestrationService = mock(RevisitOrchestrationService.class);
        runtimeCommandService = mock(RuntimeCommandService.class);
        provider = mock(ExternalGateProviderPort.class);
        when(provider.type()).thenReturn("jenkins");
        transport = mock(ExternalHttpTransportPort.class);
        var registry = new ExternalGateProviderRegistry(List.of(provider));

        RunEntity run = new RunEntity();
        run.setId(runId);
        run.setStatus(RunStatus.WAITING_EXTERNAL_GATE);
        run.setCurrentNodeId("N2NGate");
        run.setFlowSnapshotJson(FLOW_SNAPSHOT);
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));

        ExternalGateExecutionEntity execution = ExternalGateExecutionEntity.builder()
                .id(executionId)
                .runId(runId)
                .nodeExecutionId(nodeExecutionId)
                .nodeId("N2NGate")
                .bindingId(bindingId)
                .adapterId("jenkins@test")
                .providerType("jenkins")
                .completionMode(ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode.POLLING)
                .status(ExternalGateExecutionStatus.WAITING)
                .deadlineAt(Instant.now().plusSeconds(600))
                .startedAt(Instant.now())
                .build();
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        when(txService.claimForResolving(executionId)).thenReturn(Optional.of(execution));
        when(txService.claimForTerminal(eq(executionId), any())).thenReturn(Optional.of(execution));
        when(bindingRepo.findById(bindingId)).thenReturn(Optional.of(
                RunExternalGateBindingEntity.builder()
                        .id(bindingId).runId(runId).nodeId("N2NGate").adapterId("jenkins@test")
                        .configYaml("connection: {}").configSha256("x")
                        .bindingSource("AUTO_SINGLE").boundAt(Instant.now()).build()));
        ExternalAdapterConfigEntity adapter = ExternalAdapterConfigEntity.builder()
                .id("jenkins@test").providerType("jenkins").displayName("t")
                .configYaml("connection: {}").configSha256("x").secretRef("mem://1")
                .createdAt(Instant.now()).updatedAt(Instant.now()).build();
        lenient().when(adapterConfigRepository.findById("jenkins@test")).thenReturn(Optional.of(adapter));
        lenient().when(secretStore.resolve("mem://1")).thenReturn("token".getBytes(StandardCharsets.UTF_8));

        var mapper = new ObjectMapper();
        var decisions = new ExternalGateTerminalDecisionService(registry, transport,
                mock(ExternalGateExchangeJournal.class), bindingRepo, adapterConfigRepository, secretStore, mapper,
                new ExternalGateProperties());
        service = new ExternalGateResolutionService(executionRepository, txService, runRepository,
                nodeExecutionRepository, runStateTxService, nodeExecutionTxService, revisitOrchestrationService,
                runtimeCommandService, auditTxService, new JsonPayloads(mapper), mapper, decisions);
    }

    private ExternalGateProviderPort.GateDecision decision(ExternalGateProviderPort.GateOutcome outcome) {
        return new ExternalGateProviderPort.GateDecision(
                outcome, "JENKINS_TEST_FAILURE", "3 of 128 tests failed", null);
    }

    @Test
    void successOutcomeAppliesOnSuccessTransition() {
        when(provider.buildDecision(any(), any(), any()))
                .thenReturn(decision(ExternalGateProviderPort.GateOutcome.SUCCESS));

        service.resolveTerminal(executionId,
                new ExternalGateProviderPort.TerminalResult(ExternalGateProviderPort.GateOutcome.SUCCESS,
                        "SUCCESS", 7, "https://j/7/"),
                "POLL", null);

        verify(runStateTxService).applyTransition(eq(runId), eq(nodeExecutionId), isNull(),
                eq("deploy"), eq("on_success"), any());
        verify(revisitOrchestrationService, never()).revisit(any(), any(), any(), any());
        verify(runtimeCommandService).dispatchProcessRunStep(runId);
    }

    @Test
    void reworkOutcomeGoesThroughRevisitWithSessionPolicy() {
        when(provider.buildDecision(any(), any(), any()))
                .thenReturn(decision(ExternalGateProviderPort.GateOutcome.REWORK));
        when(nodeExecutionRepository.countByRunIdAndNodeIdAndStatus(runId, "N2NGate", NodeExecutionStatus.SUCCEEDED))
                .thenReturn(1);

        service.resolveTerminal(executionId,
                new ExternalGateProviderPort.TerminalResult(ExternalGateProviderPort.GateOutcome.REWORK,
                        "FAILURE", 7, "https://j/7/"),
                "CALLBACK", null);

        ArgumentCaptor<RevisitDecision> captor = ArgumentCaptor.forClass(RevisitDecision.class);
        verify(revisitOrchestrationService).revisit(any(), eq(nodeExecutionId), isNull(), captor.capture());
        assertThat(captor.getValue().sourceNodeId()).isEqualTo("N2NGate");
        assertThat(captor.getValue().targetNodeId()).isEqualTo("coding-agent");
        assertThat(captor.getValue().keepChanges()).isTrue();
        assertThat(captor.getValue().sessionPolicy()).isEqualTo(ReworkSessionPolicy.RESUME_PREVIOUS_SESSION);
        verify(runStateTxService, never()).applyTransition(any(), any(), any(), anyString(), anyString(), any());
    }

    @Test
    void loopExhaustionRoutesToImplicitFailureInsteadOfRework() {
        when(provider.buildDecision(any(), any(), any()))
                .thenReturn(decision(ExternalGateProviderPort.GateOutcome.REWORK));
        // уже 2 успешных завершения узла, max_loop_count=2 → исчерпан
        when(nodeExecutionRepository.countByRunIdAndNodeIdAndStatus(runId, "N2NGate", NodeExecutionStatus.SUCCEEDED))
                .thenReturn(3);

        service.resolveTerminal(executionId,
                new ExternalGateProviderPort.TerminalResult(ExternalGateProviderPort.GateOutcome.REWORK,
                        "FAILURE", 7, null),
                "POLL", null);

        verify(revisitOrchestrationService, never()).revisit(any(), any(), any(), any());
        verify(runStateTxService).applyTransition(eq(runId), eq(nodeExecutionId), isNull(),
                eq("failed-terminal"), eq("implicit_failure"), any());
    }

    @Test
    void technicalFailureMarksNodeFailedAndRoutesImplicitFailure() {
        service.technicalFailure(executionId, "AUTH_FAILURE", "Jenkins rejected credentials");

        verify(nodeExecutionTxService).markNodeExecutionFailed(eq(runId), eq(nodeExecutionId),
                eq("AUTH_FAILURE"), anyString(), anyString(), any());
        verify(runStateTxService).applyTransition(eq(runId), eq(nodeExecutionId), isNull(),
                eq("failed-terminal"), eq("implicit_failure"), any());
    }

    @Test
    void timeoutAppliesOnTimeoutTransitionAndMarksTimedOut() {
        service.applyTimeout(executionId);

        verify(txService).markTimedOut(eq(executionId), anyString());
        verify(runStateTxService).applyTransition(eq(runId), eq(nodeExecutionId), isNull(),
                eq("failed-terminal"), eq("on_timeout"), any());
        verify(runtimeCommandService).dispatchProcessRunStep(runId);
    }

    @Test
    void timeoutIsAuditedWithItsCodeAndMessage() {
        service.applyTimeout(executionId);

        ArgumentCaptor<Object> auditedPayload = ArgumentCaptor.forClass(Object.class);
        verify(auditTxService).appendAudit(eq(runId), eq(nodeExecutionId), isNull(), eq("external_gate_timed_out"),
                any(), any(), auditedPayload.capture());
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = (Map<String, Object>) auditedPayload.getValue();
        assertThat(payload).containsEntry("error_code", "EXTERNAL_GATE_DEADLINE")
                .containsEntry("error_message", "External gate did not complete before deadline");
    }

    @Test
    void timeoutLosesRaceWhenGateAlreadyClaimedOrResolved() {
        when(txService.claimForResolving(executionId)).thenReturn(Optional.empty());
        when(txService.claimForTerminal(eq(executionId), any())).thenReturn(Optional.empty());

        service.applyTimeout(executionId);

        verify(txService, never()).markTimedOut(any(), anyString());
        verify(runStateTxService, never()).applyTransition(any(), any(), any(), anyString(), anyString(), any());
    }

    @Test
    void revisitFailureAfterTerminalResolutionCrashesRunForManualRecovery() {
        when(provider.buildDecision(any(), any(), any()))
                .thenReturn(decision(ExternalGateProviderPort.GateOutcome.REWORK));
        when(nodeExecutionRepository.countByRunIdAndNodeIdAndStatus(runId, "N2NGate", NodeExecutionStatus.SUCCEEDED))
                .thenReturn(1);
        org.mockito.Mockito.doThrow(new RuntimeException("git checkout checkpoint failed"))
                .when(revisitOrchestrationService).revisit(any(), any(), any(), any());
        // После completeResolved гейт уже терминален — recovery обязан увидеть RESOLVED
        ExternalGateExecutionEntity resolved = executionRepository.findById(executionId).orElseThrow();
        resolved.setStatus(ExternalGateExecutionStatus.RESOLVED);
        resolved.setRoute("on_rework");

        service.resolveTerminal(executionId,
                new ExternalGateProviderPort.TerminalResult(ExternalGateProviderPort.GateOutcome.REWORK,
                        "FAILURE", 7, null),
                "POLL", null);

        verify(runStateTxService).markExternalGateTransitionCrashed(eq(runId), eq(nodeExecutionId),
                org.mockito.ArgumentMatchers.contains("git checkout checkpoint failed"));
    }

    @Test
    void orphanedSuccessResumesFlowTransition() {
        // P0: процесс умер МЕЖДУ транзакцией статуса (RESOLVED зафиксирован) и
        // транзакцией перехода рана — свип должен довести ран до терминала, а не
        // оставить его в WAITING_EXTERNAL_GATE навсегда
        ExternalGateExecutionEntity resolved = executionRepository.findById(executionId).orElseThrow();
        resolved.setStatus(ExternalGateExecutionStatus.RESOLVED);
        resolved.setRoute("on_success");
        when(nodeExecutionRepository.findByIdAndRunId(nodeExecutionId, runId)).thenReturn(Optional.of(
                NodeExecutionEntity.builder().id(nodeExecutionId).runId(runId).nodeId("N2NGate")
                        .nodeKind("external_gate").status(NodeExecutionStatus.SUCCEEDED).build()));

        service.recoverOrphanedTerminal(executionId);

        verify(runStateTxService).applyTransition(eq(runId), eq(nodeExecutionId), isNull(),
                eq("deploy"), eq("on_success"), any());
        verify(runtimeCommandService).dispatchProcessRunStep(runId);
    }

    @Test
    void orphanedReworkCrashesRunWithoutReplayingWorkspaceChanges() {
        ExternalGateExecutionEntity resolved = executionRepository.findById(executionId).orElseThrow();
        resolved.setStatus(ExternalGateExecutionStatus.RESOLVED);
        resolved.setRoute("on_rework");

        service.recoverOrphanedTerminal(executionId);

        verify(runStateTxService).markExternalGateTransitionCrashed(eq(runId), eq(nodeExecutionId),
                org.mockito.ArgumentMatchers.contains("manual recovery"));
        verify(revisitOrchestrationService, never()).revisit(any(), any(), any(), any());
    }

    @Test
    void orphanedTimeoutResumesTimeoutRoute() {
        ExternalGateExecutionEntity timedOut = executionRepository.findById(executionId).orElseThrow();
        timedOut.setStatus(ExternalGateExecutionStatus.TIMED_OUT);
        timedOut.setRoute("on_timeout");
        when(nodeExecutionRepository.findByIdAndRunId(nodeExecutionId, runId)).thenReturn(Optional.of(
                NodeExecutionEntity.builder().id(nodeExecutionId).runId(runId).nodeId("N2NGate")
                        .nodeKind("external_gate").status(NodeExecutionStatus.WAITING_EXTERNAL_GATE).build()));

        service.recoverOrphanedTerminal(executionId);

        verify(nodeExecutionTxService).markNodeExecutionSucceeded(eq(runId), eq(nodeExecutionId),
                eq("N2NGate"), isNull());
        verify(runStateTxService).applyTransition(eq(runId), eq(nodeExecutionId), isNull(),
                eq("failed-terminal"), eq("on_timeout"), any());
        verify(runtimeCommandService).dispatchProcessRunStep(runId);
    }

    @Test
    void duplicateResolutionIsIdempotent() {
        when(txService.claimForResolving(executionId)).thenReturn(Optional.empty());
        when(txService.claimForTerminal(eq(executionId), any())).thenReturn(Optional.empty());

        service.resolveTerminal(executionId,
                new ExternalGateProviderPort.TerminalResult(ExternalGateProviderPort.GateOutcome.SUCCESS,
                        "SUCCESS", 7, null),
                "CALLBACK", null);

        verify(runStateTxService, never()).applyTransition(any(), any(), any(), anyString(), anyString(), any());
        verify(revisitOrchestrationService, never()).revisit(any(), any(), any(), any());
    }

    @Test
    void lateEventAuditCarriesRealRunIdNotBeNull() {
        // audit_events.run_id NOT NULL: null в позднем событии ронял вставку и
        // превращал идемпотентный ответ (202/пустой claim) в 500 на реальной БД
        when(txService.claimForResolving(executionId)).thenReturn(Optional.empty());
        when(txService.claimForTerminal(eq(executionId), any())).thenReturn(Optional.empty());

        service.resolveTerminal(executionId,
                new ExternalGateProviderPort.TerminalResult(ExternalGateProviderPort.GateOutcome.SUCCESS,
                        "SUCCESS", 7, null),
                "POLL", null);

        verify(auditTxService).appendAudit(eq(runId), eq(nodeExecutionId), isNull(),
                eq("external_gate_late_event"), any(), anyString(), any());
    }

    @Test
    void bulkyEvidenceDoesNotBlowUpStepSummary() {
        // контракт-артефакт/console могут тянуть сотни килобайт: step_summary обязан
        // остаться ограниченным — тяжёлые вложения срезаются с маркером
        com.fasterxml.jackson.databind.node.ObjectNode details =
                new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode();
        details.put("console_excerpt", "x".repeat(400_000));
        when(provider.buildDecision(any(), any(), any())).thenReturn(
                new ExternalGateProviderPort.GateDecision(
                        ExternalGateProviderPort.GateOutcome.SUCCESS, "JENKINS_SUCCESS", "ok", details));

        service.resolveTerminal(executionId,
                new ExternalGateProviderPort.TerminalResult(ExternalGateProviderPort.GateOutcome.SUCCESS,
                        "SUCCESS", 7, null),
                "POLL", null);

        ArgumentCaptor<String> summaryCaptor = ArgumentCaptor.forClass(String.class);
        verify(txService).completeResolved(eq(executionId), eq("on_success"), summaryCaptor.capture(), isNull());
        String summaryJson = summaryCaptor.getValue();
        assertThat(summaryJson.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
                .isLessThanOrEqualTo(262144);
        assertThat(summaryJson).contains("\"summary_truncated\":true");
        assertThat(summaryJson).doesNotContain("console_excerpt");
    }
}
