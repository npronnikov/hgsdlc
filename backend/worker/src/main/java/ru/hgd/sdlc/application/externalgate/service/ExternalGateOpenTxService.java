package ru.hgd.sdlc.application.externalgate.service;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.externalgate.port.out.OwnedExternalGateCallbackRepository;
import ru.hgd.sdlc.application.webhook.service.AfterCommitHookDispatcher;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus;
import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class ExternalGateOpenTxService {
    private final ExternalGateExecutionRepository executionRepository;
    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionRunScheduleRepository schedules;
    private final RunWorkerQueueRepository workerQueue;
    private final AuditTxService auditTxService;
    private final AfterCommitHookDispatcher hookDispatcher;
    private final ExternalGateProperties properties;
    private OwnedExternalGateCallbackRepository ownedCallbacks;

    @Autowired(required = false)
    void configureOwnedCallbacks(OwnedExternalGateCallbackRepository ownedCallbacks) {
        this.ownedCallbacks = ownedCallbacks;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ExternalGateExecutionEntity openLegacyExternalGate(
            RunEntity run,
            NodeExecutionEntity nodeExecution,
            RunExternalGateBindingEntity binding,
            ExternalAdapterConfigEntity adapter
    ) {
        return openGate(run, nodeExecution, binding, adapter, Instant.now(), false);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean openOwnedExternalGate(RunWork work, ExternalGateRunPreparation.PreparedGate prepared) {
        if (work.attemptId() == null || !workerQueue.lockForTransition(work, RunStatus.RUNNING)) return false;
        var run = runRepository.findById(work.runId()).orElseThrow();
        var attempt = nodeExecutionRepository.findByIdAndRunId(work.attemptId(), work.runId()).orElseThrow();
        var binding = prepared.binding();
        if (!work.runId().equals(binding.getRunId()) || !work.nodeId().equals(binding.getNodeId())
                || !binding.getAdapterId().equals(prepared.adapter().getId())
                || !run.getProjectId().equals(prepared.adapter().getProjectId())
                || attempt.getStatus() != NodeExecutionStatus.RUNNING || !NodeKind.EXTERNAL_GATE.equals(attempt.getNodeKind())
                || (run.usesPerAttemptCheckpoints() && !Boolean.TRUE.equals(attempt.getCurrentLine()))) return false;
        var now = ownedCallbacks == null ? Instant.now() : ownedCallbacks.databaseNow();
        openGate(run, attempt, binding, prepared.adapter(), now, true);
        if (run.getScheduleId() != null) {
            schedules.updateLastRunStatusIfLastRunMatches(run.getScheduleId(), run.getId(), "waiting_external_gate", now);
        }
        return true;
    }

    private ExternalGateExecutionEntity openGate(RunEntity run, NodeExecutionEntity nodeExecution, RunExternalGateBindingEntity binding,
            ExternalAdapterConfigEntity adapter, Instant now, boolean owned) {
        var settings = ExternalGateSettingsSnapshot.from(binding, adapter);
        java.time.Duration timeout = java.time.Duration.ofSeconds(settings.timeoutSeconds());
        UUID executionId = UUID.randomUUID();
        String callbackUrl = null;
        if (settings.mode() == ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode.CALLBACK) {
            // Внешней job передаётся URL; отдельный Callback-токен пользователь хранит в её секретах.
            callbackUrl = ExternalGateCallbackUrl.forAttempt(properties.getPublicBaseUrl(), run.getId(), executionId);
        }
        ExternalGateExecutionEntity execution = executionRepository.save(ExternalGateExecutionEntity.builder()
                .id(executionId)
                .runId(run.getId())
                .nodeExecutionId(nodeExecution.getId())
                .debugContinuationEpoch(run.getDebugContinuationEpoch())
                .nodeId(nodeExecution.getNodeId())
                .bindingId(binding.getId())
                .adapterId(binding.getAdapterId())
                .providerType(extractProviderType(binding.getAdapterId()))
                .completionMode(settings.mode())
                .pollIntervalSeconds(settings.pollSeconds())
                .status(ExternalGateExecutionStatus.DISPATCH_PENDING)
                .deadlineAt(now.plus(timeout))
                .externalPhase("QUEUE")
                .startedAt(now)
                .callbackUrl(callbackUrl)
                .build());

        nodeExecution.setStatus(NodeExecutionStatus.WAITING_EXTERNAL_GATE);
        nodeExecutionRepository.save(nodeExecution);

        run.setStatus(RunStatus.WAITING_EXTERNAL_GATE);
        runRepository.save(run);

        var event = Map.of(
                        "external_gate_id", execution.getId().toString(),
                        "adapter_id", binding.getAdapterId(),
                        "provider_type", execution.getProviderType(),
                        "completion_mode", settings.mode().name(),
                        "deadline_at", execution.getDeadlineAt().toString());
        if (owned) {
            auditTxService.appendAuditInCurrentTransaction(run.getId(), nodeExecution.getId(), null,
                    "external_gate_opened", ActorType.SYSTEM, "runtime", event);
        } else {
            auditTxService.appendAudit(run.getId(), nodeExecution.getId(), null,
                    "external_gate_opened", ActorType.SYSTEM, "runtime", event);
        }
        hookDispatcher.dispatch(run.getId(),
                ru.hgd.sdlc.domain.webhook.WebhookEvent.EXTERNAL_GATE_WAITING);
        return execution;
    }

    private static String extractProviderType(String adapterId) {
        int at = adapterId.indexOf('@');
        return at > 0 ? adapterId.substring(0, at) : adapterId;
    }
}
