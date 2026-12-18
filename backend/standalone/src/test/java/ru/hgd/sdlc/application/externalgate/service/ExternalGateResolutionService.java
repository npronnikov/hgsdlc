package ru.hgd.sdlc.application.externalgate.service;

import org.springframework.context.annotation.Conditional;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.HandlerConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.RevisitOrchestrationService;
import ru.hgd.sdlc.application.execution.service.RuntimeCommandService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.DebugWorkerEpochService;
import ru.hgd.sdlc.application.execution.support.RunWorkflowLockService;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.ReworkSessionPolicy;
import ru.hgd.sdlc.domain.execution.RevisitDecision;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Завершение внешнего гейта: терминальный observation → evidence → доверенный
 * step-summary → выбор маршрута → продолжение Flow. on_rework проходит через
 * существующую revisit-машину (keep_changes/session_policy/чекпоинт), технические
 * ошибки — через implicit failure в failure_node_id, как у ai/command узлов.
 */
@Conditional(WorkerExecutionMode.PreviousSchema.class)
@Service
public class ExternalGateResolutionService {

    private static final Logger log = LoggerFactory.getLogger(ExternalGateResolutionService.class);

    private final ExternalGateExecutionRepository executionRepository;
    private final ExternalGateTxService txService;
    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final RunStateTxService runStateTxService;
    private final NodeExecutionTxService nodeExecutionTxService;
    private final RevisitOrchestrationService revisitOrchestrationService;
    private final RuntimeCommandService runtimeCommandService;
    private final AuditTxService auditTxService;
    private final JsonPayloads jsonPayloads;
    private final ObjectMapper objectMapper;
    private final ExternalGateTerminalDecisionService decisions;
    private DebugWorkerEpochService workerEpochs;
    private RunWorkflowLockService workflowLocks;
    private ru.hgd.sdlc.application.execution.service.DebugContinuationTxService continuationTx;

    @org.springframework.beans.factory.annotation.Autowired
    void setEpochCoordination(DebugWorkerEpochService workerEpochs, RunWorkflowLockService workflowLocks) {
        this.workerEpochs = workerEpochs;
        this.workflowLocks = workflowLocks;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setDebugContinuationGuard(
            ru.hgd.sdlc.application.execution.service.DebugContinuationTxService continuationTx) {
        this.continuationTx = continuationTx;
    }

    public ExternalGateResolutionService(
            ExternalGateExecutionRepository executionRepository,
            ExternalGateTxService txService,
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            RunStateTxService runStateTxService,
            NodeExecutionTxService nodeExecutionTxService,
            RevisitOrchestrationService revisitOrchestrationService,
            RuntimeCommandService runtimeCommandService,
            AuditTxService auditTxService,
            JsonPayloads jsonPayloads,
            ObjectMapper objectMapper,
            ExternalGateTerminalDecisionService decisions
    ) {
        this.executionRepository = executionRepository;
        this.txService = txService;
        this.runRepository = runRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.runStateTxService = runStateTxService;
        this.nodeExecutionTxService = nodeExecutionTxService;
        this.revisitOrchestrationService = revisitOrchestrationService;
        this.runtimeCommandService = runtimeCommandService;
        this.auditTxService = auditTxService;
        this.jsonPayloads = jsonPayloads;
        this.objectMapper = objectMapper;
        this.decisions = decisions;
    }

    /**
     * Терминальный результат внешней системы. Идемпотентен: конкурирующий
     * завершитель получает пустой claim и выходит (позднее событие — только аудит).
     */
    public void resolveTerminal(UUID executionId, ExternalGateProviderPort.TerminalResult terminal,
                                String resolutionSource, UUID terminalExchangeId) {
        withCallback(executionId, () -> resolveTerminalActive(executionId, terminal, resolutionSource, terminalExchangeId));
    }

    private void resolveTerminalActive(UUID executionId, ExternalGateProviderPort.TerminalResult terminal,
                                String resolutionSource, UUID terminalExchangeId) {
        Optional<ExternalGateExecutionEntity> claimed = txService.claimForTerminal(executionId, terminalExchangeId);
        if (claimed.isEmpty()) {
            auditLateEvent(executionId, resolutionSource);
            return;
        }
        ExternalGateExecutionEntity execution = claimed.get();
        try {
            RunEntity run = runRepository.findById(execution.getRunId()).orElse(null);
            if (run == null || run.getStatus().isTerminal()) {
                txService.markCancelled(executionId);
                return;
            }
            FlowModel flowModel = parseFlowSnapshot(run);
            NodeModel node = requireNode(flowModel, execution.getNodeId());

            var decision = decisions.prepareTerminalDecision(execution, terminal, false);

            String handlerName = decision.outcome() == ExternalGateProviderPort.GateOutcome.SUCCESS
                    ? TransitionName.ON_SUCCESS : TransitionName.ON_REWORK;
            HandlerConfig handler = node.getHandler(handlerName);
            if (handler == null) {
                technicalFailureLocked(execution, run, flowModel, "TRANSITION_NOT_FOUND",
                        "Handler " + handlerName + " missing on external_gate node " + node.getId());
                return;
            }

            String summaryJson = decisions.buildStepSummary(node, handlerName, resolutionSource, decision);
            nodeExecutionTxService.markNodeExecutionSucceeded(
                    run.getId(), execution.getNodeExecutionId(), node.getId(), summaryJson);

            // Цикл исчерпан: как у ai/command — implicit failure вместо очередного rework
            if (TransitionName.ON_REWORK.equals(handlerName) && handler.getMaxLoopCount() != null) {
                int completedCount = nodeExecutionRepository.countByRunIdAndNodeIdAndStatus(
                        run.getId(), node.getId(), NodeExecutionStatus.SUCCEEDED);
                if (completedCount > handler.getMaxLoopCount()) {
                    auditTxService.appendAudit(run.getId(), execution.getNodeExecutionId(), null,
                            "external_gate_loop_exhausted", ActorType.SYSTEM, "runtime",
                            jsonPayloads.mapOf(
                                    "node_id", node.getId(),
                                    "completed_count", completedCount,
                                    "max_loop_count", handler.getMaxLoopCount()));
                    nodeExecutionTxService.markNodeExecutionFailed(run.getId(), execution.getNodeExecutionId(),
                            "MAX_LOOP_COUNT_EXCEEDED",
                            "Max loop count exceeded for external_gate node " + node.getId(),
                            "external_gate_loop_exhausted",
                            jsonPayloads.mapOf("completed_count", completedCount,
                                    "max_loop_count", handler.getMaxLoopCount()));
                    txService.completeResolved(executionId, TransitionName.IMPLICIT_FAILURE,
                            summaryJson, terminalExchangeId);
                    applyImplicitFailure(run, flowModel, execution, "MAX_LOOP_COUNT_EXCEEDED",
                            "External gate rework loop exhausted on node " + node.getId());
                    return;
                }
            }

            txService.completeResolved(executionId, handlerName, summaryJson, terminalExchangeId);
            auditTxService.appendAudit(run.getId(), execution.getNodeExecutionId(), null,
                    "external_gate_resolved", ActorType.SYSTEM, "runtime",
                    jsonPayloads.mapOf(
                            "external_gate_id", executionId.toString(),
                            "route", handlerName,
                            "resolution_source", resolutionSource,
                            "reason_code", decision.reasonCode()));

            if (TransitionName.ON_REWORK.equals(handlerName)) {
                ReworkSessionPolicy sessionPolicy = ReworkSessionPolicy.fromApiValue(handler.getSessionPolicy());
                revisitOrchestrationService.revisit(run, execution.getNodeExecutionId(), null,
                        new RevisitDecision(
                                node.getId(),
                                handlerName,
                                handler.getTransition(),
                                !Boolean.FALSE.equals(handler.getKeepChanges()),
                                sessionPolicy,
                                null,
                                null));
            } else {
                runStateTxService.applyTransition(run.getId(), execution.getNodeExecutionId(), null,
                        handler.getTransition(), handlerName,
                        jsonPayloads.mapOf("external_gate_id", executionId.toString()));
            }
            runtimeCommandService.dispatchProcessRunStep(run.getId());
        } catch (RuntimeException ex) {
            log.error("external_gate_resolution_failed executionId={}", executionId, ex);
            recoverFromResolutionFailure(executionId, ex);
        }
    }

    /**
     * Позднее событие (гейт параллельно разрешён) — только аудит. Аудит берёт
     * run_id из строки execution: колонка audit_events.run_id NOT NULL, null
     * ронял вставку и превращал идемпотентный ответ в 500. Сбой аудита не
     * должен ломать сам идемпотентный ответ.
     */
    private void auditLateEvent(UUID executionId, String resolutionSource) {
        try {
            ExternalGateExecutionEntity execution = executionRepository.findById(executionId).orElse(null);
            if (execution == null) {
                return;
            }
            auditTxService.appendAudit(execution.getRunId(), execution.getNodeExecutionId(), null,
                    "external_gate_late_event", ActorType.SYSTEM, "runtime",
                    jsonPayloads.mapOf("external_gate_id", executionId.toString(),
                            "resolution_source", resolutionSource));
        } catch (RuntimeException ex) {
            log.warn("external_gate_late_event_audit_failed executionId={}", executionId, ex);
        }
    }

    /** Complete durable, side-effect-free routes after a restart. Rework needs manual recovery. */
    public void recoverOrphanedTerminal(UUID executionId) {
        withCallback(executionId, () -> {
            ExternalGateExecutionEntity execution = executionRepository.findById(executionId).orElse(null);
            if (execution == null) return;
            RunEntity run = runRepository.findById(execution.getRunId()).orElse(null);
            if (run == null || run.getStatus() != ru.hgd.sdlc.domain.execution.RunStatus.WAITING_EXTERNAL_GATE
                    || !execution.getNodeId().equals(run.getCurrentNodeId())) return;
            try {
                FlowModel flow = parseFlowSnapshot(run);
                if (execution.getStatus() == ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus.RESOLVED
                        && TransitionName.ON_SUCCESS.equals(execution.getRoute())) {
                    resumeSimpleRoute(execution, run, flow, TransitionName.ON_SUCCESS);
                } else if (execution.getStatus() == ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus.TIMED_OUT) {
                    resumeSimpleRoute(execution, run, flow, TransitionName.ON_TIMEOUT);
                } else {
                    recoverFromResolutionFailure(executionId,
                            new IllegalStateException("terminal route requires manual recovery after restart"));
                }
            } catch (RuntimeException ex) {
                recoverFromResolutionFailure(executionId, ex);
            }
        });
    }

    private void resumeSimpleRoute(ExternalGateExecutionEntity execution, RunEntity run,
                                   FlowModel flow, String route) {
        NodeModel node = requireNode(flow, execution.getNodeId());
        HandlerConfig handler = node.getHandler(route);
        if (handler == null) {
            throw new IllegalStateException("Missing " + route + " handler on " + node.getId());
        }
        var source = nodeExecutionRepository.findByIdAndRunId(execution.getNodeExecutionId(), run.getId())
                .orElseThrow(() -> new IllegalStateException("External gate node execution missing"));
        if (source.getStatus() != NodeExecutionStatus.SUCCEEDED) {
            if (TransitionName.ON_TIMEOUT.equals(route)
                    && source.getStatus() == NodeExecutionStatus.WAITING_EXTERNAL_GATE) {
                nodeExecutionTxService.markNodeExecutionSucceeded(run.getId(), source.getId(),
                        node.getId(), execution.getStepSummaryJson());
            } else {
                throw new IllegalStateException("External gate source is not ready for " + route);
            }
        }
        runStateTxService.applyTransition(run.getId(), source.getId(), null,
                handler.getTransition(), route,
                jsonPayloads.mapOf("external_gate_id", execution.getId().toString(),
                        "recovered_after_restart", true));
        auditTxService.appendAudit(run.getId(), source.getId(), null,
                "external_gate_transition_recovered", ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf("external_gate_id", execution.getId().toString(), "route", route));
        runtimeCommandService.dispatchProcessRunStep(run.getId());
    }

    private void recoverFromResolutionFailure(UUID executionId, RuntimeException cause) {
        try {
            ExternalGateExecutionEntity current = executionRepository.findById(executionId).orElse(null);
            if (current == null) {
                return;
            }
            // Все три статуса пишутся отдельной REQUIRES_NEW-транзакцией ДО перехода
            // рана — любой из них может осиротеть. Не-терминальные статусы — живой
            // или откатываемый claim.
            if (current.getStatus() != ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus.RESOLVED
                    && current.getStatus() != ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus.TIMED_OUT
                    && current.getStatus() != ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus.FAILED) {
                releaseClaim(executionId);
                return;
            }
            RunEntity run = runRepository.findById(current.getRunId()).orElse(null);
            // Действуем только на ран, всё ещё припаркованный на этом гейте. Ран,
            // уже ушедший из WAITING_EXTERNAL_GATE (переход успел примениться,
            // сбойнулся только хвост резолюции), recovery терминировать нельзя
            if (run == null || run.getStatus() != ru.hgd.sdlc.domain.execution.RunStatus.WAITING_EXTERNAL_GATE) {
                return;
            }
            auditTxService.appendAudit(run.getId(), current.getNodeExecutionId(), null,
                    "external_gate_transition_failed", ActorType.SYSTEM, "runtime",
                    jsonPayloads.mapOf(
                            "external_gate_id", executionId.toString(),
                            "gate_status", current.getStatus().name(),
                            "route", String.valueOf(current.getRoute()),
                            "error", String.valueOf(cause.getMessage())));
            runStateTxService.markExternalGateTransitionCrashed(run.getId(), current.getNodeExecutionId(),
                    "Gate finished (" + current.getStatus() + ", route " + current.getRoute()
                            + ") but flow transition was interrupted: " + cause.getMessage());
        } catch (RuntimeException recoveryEx) {
            log.error("external_gate_recovery_failed executionId={}", executionId, recoveryEx);
            releaseClaim(executionId);
        }
    }

    /** Техническая ошибка (auth/секрет/битый ответ): implicit failure в failure_node_id. */
    public void technicalFailure(UUID executionId, String errorCode, String message) {
        withCallback(executionId, () -> technicalFailureActive(executionId, errorCode, message));
    }

    private void technicalFailureActive(UUID executionId, String errorCode, String message) {
        Optional<ExternalGateExecutionEntity> claimed = txService.claimForResolving(executionId);
        if (claimed.isEmpty()) {
            return;
        }
        ExternalGateExecutionEntity execution = claimed.get();
        RunEntity run = runRepository.findById(execution.getRunId()).orElse(null);
        if (run == null || run.getStatus().isTerminal()) {
            txService.markCancelled(executionId);
            return;
        }
        FlowModel flowModel = parseFlowSnapshot(run);
        txService.markFailed(executionId, errorCode);
        nodeExecutionTxService.markNodeExecutionFailed(run.getId(), execution.getNodeExecutionId(),
                errorCode, message, "external_gate_technical_failure",
                jsonPayloads.mapOf("error_code", errorCode));
        applyImplicitFailure(run, flowModel, execution, errorCode, message);
    }

    /**
     * Deadline истёк в любом режиме (в callback поллинга нет — сканер единственная защита).
     * Обязательно через claim: без CAS сканер мог бы перезаписать уже RESOLVED-гейт
     * и применить on_timeout поверх чужого on_success (двойной переход рана).
     */
    public void applyTimeout(UUID executionId) {
        withCallback(executionId, () -> applyTimeoutActive(executionId));
    }

    private void applyTimeoutActive(UUID executionId) {
        Optional<ExternalGateExecutionEntity> claimed = txService.claimForResolving(executionId);
        if (claimed.isEmpty()) {
            // Гейт параллельно разрешён (poll/callback) — deadline проиграл гонку
            log.info("external_gate_timeout_lost_race executionId={}", executionId);
            return;
        }
        ExternalGateExecutionEntity execution = claimed.get();
        RunEntity run = runRepository.findById(execution.getRunId()).orElse(null);
        if (run == null || run.getStatus().isTerminal()) {
            txService.markCancelled(executionId);
            return;
        }
        FlowModel flowModel = parseFlowSnapshot(run);
        NodeModel node = requireNode(flowModel, execution.getNodeId());
        HandlerConfig handler = node.getHandler(TransitionName.ON_TIMEOUT);
        if (handler == null) {
            technicalFailureLocked(execution, run, flowModel, "TRANSITION_NOT_FOUND",
                    "on_timeout missing on external_gate node " + node.getId());
            return;
        }
        String summaryJson = decisions.buildTimeoutSummary(execution);
        txService.markTimedOut(executionId, summaryJson);
        nodeExecutionTxService.markNodeExecutionSucceeded(run.getId(), execution.getNodeExecutionId(),
                node.getId(), summaryJson);
        String errorCode = "EXTERNAL_GATE_DEADLINE";
        String errorMessage = "External gate did not complete before deadline";
        auditTxService.appendAudit(run.getId(), execution.getNodeExecutionId(), null,
                "external_gate_timed_out", ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf("external_gate_id", execution.getId().toString(),
                        "deadline_at", execution.getDeadlineAt().toString(),
                        "error_code", errorCode,
                        "error_message", errorMessage));
        runStateTxService.applyTransition(run.getId(), execution.getNodeExecutionId(), null,
                handler.getTransition(), TransitionName.ON_TIMEOUT,
                jsonPayloads.mapOf("external_gate_id", execution.getId().toString()));
        runtimeCommandService.dispatchProcessRunStep(run.getId());
    }

    private void technicalFailureLocked(
            ExternalGateExecutionEntity execution,
            RunEntity run,
            FlowModel flowModel,
            String errorCode,
            String message
    ) {
        txService.markFailed(execution.getId(), errorCode);
        nodeExecutionTxService.markNodeExecutionFailed(run.getId(), execution.getNodeExecutionId(),
                errorCode, message, "external_gate_technical_failure",
                jsonPayloads.mapOf("error_code", errorCode));
        applyImplicitFailure(run, flowModel, execution, errorCode, message);
    }

    private void applyImplicitFailure(
            RunEntity run,
            FlowModel flowModel,
            ExternalGateExecutionEntity execution,
            String errorCode,
            String message
    ) {
        String failureNodeId = flowModel.getFailureNodeId();
        if (failureNodeId == null || failureNodeId.isBlank()) {
            runStateTxService.failRun(run.getId(), errorCode, message);
            return;
        }
        runStateTxService.applyTransition(run.getId(), execution.getNodeExecutionId(), null,
                failureNodeId, TransitionName.IMPLICIT_FAILURE,
                jsonPayloads.mapOf(
                        "error_code", errorCode,
                        "error_message", message,
                        "failed_node_id", execution.getNodeId()));
        runtimeCommandService.dispatchProcessRunStep(run.getId());
    }

    private void withCallback(UUID executionId, Runnable action) {
        if (workerEpochs == null || workflowLocks == null) {
            action.run();
            return;
        }
        ExternalGateExecutionEntity external = executionRepository.findById(executionId).orElse(null);
        if (external == null) return;
        UUID runId = external.getRunId();
        boolean accepted = workflowLocks.withLock(runId, () -> {
            if (continuationTx != null) {
                try {
                    continuationTx.requireNoPendingGitRestore(runId);
                } catch (ru.hgd.sdlc.domain.shared.ConflictException ex) {
                    return false;
                }
            }
            RunEntity run = runRepository.findById(runId).orElse(null);
            if (run == null) return false;
            if (external.getDebugContinuationEpoch() != run.getDebugContinuationEpoch()) return false;
            if (run.usesPerAttemptCheckpoints()) {
                var nodeExecution = nodeExecutionRepository.findByIdAndRunId(external.getNodeExecutionId(), runId);
                if (nodeExecution.isEmpty() || !Boolean.TRUE.equals(nodeExecution.get().getCurrentLine())) return false;
            }
            workerEpochs.register(runId);
            return true;
        });
        if (!accepted) return;
        try {
            action.run();
        } finally {
            workerEpochs.complete(runId);
        }
    }

    private void releaseClaim(UUID executionId) {
        try {
            executionRepository.findById(executionId).ifPresent(execution -> {
                if (execution.getStatus() == ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus.RESOLVING) {
                    execution.setStatus(ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus.WAITING);
                    execution.setNextPollAt(Instant.now().plus(java.time.Duration.ofSeconds(10)));
                    executionRepository.save(execution);
                }
            });
        } catch (RuntimeException ex) {
            log.warn("external_gate_claim_release_failed executionId={}", executionId, ex);
        }
    }

    private FlowModel parseFlowSnapshot(RunEntity run) {
        try {
            return objectMapper.readValue(run.getFlowSnapshotJson(), FlowModel.class);
        } catch (Exception ex) {
            throw new IllegalStateException("Invalid run flow_snapshot_json", ex);
        }
    }

    private NodeModel requireNode(FlowModel flowModel, String nodeId) {
        if (flowModel.getNodes() != null) {
            for (NodeModel node : flowModel.getNodes()) {
                if (node != null && nodeId.equals(node.getId())) {
                    return node;
                }
            }
        }
        throw new IllegalStateException("Node not found in flow snapshot: " + nodeId);
    }
}
