package ru.hgd.sdlc.application.execution;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.webhook.service.HookDispatchService;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

@Service
public class PublishPipelineTxService {
    private static final Logger log = LoggerFactory.getLogger(PublishPipelineTxService.class);

    private final ExecutionRunRepository runRepository;
    private final ExecutionRunScheduleRepository runScheduleRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionAuditEventRepository auditEventRepository;
    private final JsonPayloads jsonPayloads;
    private final HookDispatchService hookDispatchService;

    public PublishPipelineTxService(
            ExecutionRunRepository runRepository,
            ExecutionRunScheduleRepository runScheduleRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ExecutionAuditEventRepository auditEventRepository,
            JsonPayloads jsonPayloads,
            HookDispatchService hookDispatchService
    ) {
        this.runRepository = runRepository;
        this.runScheduleRepository = runScheduleRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.auditEventRepository = auditEventRepository;
        this.jsonPayloads = jsonPayloads;
        this.hookDispatchService = hookDispatchService;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markRunWaitingPublish(UUID runId, UUID executionId, String nodeId) {
        RunEntity run = getRun(runId);
        if (run.getStatus() == RunStatus.CANCELLED) {
            return run;
        }
        NodeExecutionEntity execution = getNodeExecution(runId, executionId);
        execution.setStatus(NodeExecutionStatus.SUCCEEDED);
        execution.setFinishedAt(Instant.now());
        nodeExecutionRepository.save(execution);
        appendAuditInternal(
                runId,
                executionId,
                null,
                "node_execution_succeeded",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf("node_id", nodeId, "node_kind", execution.getNodeKind())
        );
        run.setStatus(RunStatus.WAITING_PUBLISH);
        run.setPublishStatus(RunPublishStatus.PENDING);
        if (run.getPublishMode() == RunPublishMode.PR) {
            run.setPushStatus(RunPublishStatus.PENDING);
            run.setPrStatus(RunPublishStatus.PENDING);
        } else if (run.getPublishMode() == RunPublishMode.BRANCH
                || run.getPublishMode() == RunPublishMode.DIRECT_PUSH) {
            run.setPushStatus(RunPublishStatus.PENDING);
            run.setPrStatus(RunPublishStatus.SKIPPED);
        } else {
            run.setPushStatus(RunPublishStatus.SKIPPED);
            run.setPrStatus(RunPublishStatus.SKIPPED);
        }
        run.setPublishErrorStep(null);
        run.setErrorCode(null);
        run.setErrorMessage(null);
        run.setFinishedAt(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        appendAuditInternal(
                runId,
                executionId,
                null,
                "run_waiting_publish",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf(
                        "publish_mode", run.getPublishMode() == null ? null : run.getPublishMode().name().toLowerCase(Locale.ROOT),
                        "work_branch", run.getWorkBranch()
                )
        );
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markPublishRunning(UUID runId) {
        RunEntity run = getRun(runId);
        if (run.getStatus() == RunStatus.CANCELLED || run.getStatus() == RunStatus.COMPLETED) {
            return run;
        }
        run.setStatus(RunStatus.WAITING_PUBLISH);
        run.setPublishStatus(RunPublishStatus.RUNNING);
        if (run.getPublishMode() == RunPublishMode.PR) {
            if (run.getPushStatus() == RunPublishStatus.FAILED) {
                run.setPushStatus(RunPublishStatus.PENDING);
            }
            if (run.getPrStatus() == RunPublishStatus.FAILED) {
                run.setPrStatus(RunPublishStatus.PENDING);
            }
        } else if (run.getPublishMode() == RunPublishMode.BRANCH
                || run.getPublishMode() == RunPublishMode.DIRECT_PUSH) {
            if (run.getPushStatus() == RunPublishStatus.FAILED || run.getPushStatus() == RunPublishStatus.SKIPPED) {
                run.setPushStatus(RunPublishStatus.PENDING);
            }
            run.setPrStatus(RunPublishStatus.SKIPPED);
        } else {
            run.setPushStatus(RunPublishStatus.SKIPPED);
            run.setPrStatus(RunPublishStatus.SKIPPED);
        }
        run.setPublishErrorStep(null);
        run.setErrorCode(null);
        run.setErrorMessage(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        appendAuditInternal(runId, null, null, "publish_started", ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf("publish_mode", run.getPublishMode() == null ? null : run.getPublishMode().name().toLowerCase(Locale.ROOT)));
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markPublishCommitSucceeded(UUID runId, String publishCommitSha) {
        RunEntity run = getRun(runId);
        run.setPublishCommitSha(TextUtil.trimToNull(publishCommitSha));
        run.setPublishStatus(RunPublishStatus.RUNNING);
        runRepository.save(run);
        appendAuditInternal(
                runId,
                null,
                null,
                "publish_commit_succeeded",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf("publish_commit_sha", TextUtil.trimToNull(publishCommitSha))
        );
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markPublishCommitSkipped(UUID runId, String reason) {
        RunEntity run = getRun(runId);
        run.setPublishStatus(RunPublishStatus.RUNNING);
        runRepository.save(run);
        appendAuditInternal(
                runId,
                null,
                null,
                "publish_commit_skipped",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf("reason", TextUtil.trimToNull(reason))
        );
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markPublishPushSucceeded(UUID runId) {
        RunEntity run = getRun(runId);
        run.setPushStatus(RunPublishStatus.SUCCEEDED);
        run.setPublishStatus(RunPublishStatus.RUNNING);
        runRepository.save(run);
        appendAuditInternal(runId, null, null, "publish_push_succeeded", ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf("work_branch", run.getWorkBranch()));
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markPublishPrSucceeded(UUID runId, String prUrl, Integer prNumber) {
        RunEntity run = getRun(runId);
        run.setPrStatus(RunPublishStatus.SUCCEEDED);
        run.setPrUrl(TextUtil.trimToNull(prUrl));
        run.setPrNumber(prNumber);
        run.setPublishStatus(RunPublishStatus.RUNNING);
        runRepository.save(run);
        appendAuditInternal(
                runId,
                null,
                null,
                "publish_pr_succeeded",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf(
                        "pr_url", TextUtil.trimToNull(prUrl),
                        "pr_number", prNumber
                )
        );
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markPublishFailed(UUID runId, String step, String errorCode, String errorMessage) {
        RunEntity run = getRun(runId);
        if (run.getStatus() == RunStatus.CANCELLED) {
            return run;
        }
        run.setStatus(RunStatus.PUBLISH_FAILED);
        run.setPublishStatus(RunPublishStatus.FAILED);
        String normalizedStep = TextUtil.trimToNull(step);
        if ("push".equals(normalizedStep)) {
            run.setPushStatus(RunPublishStatus.FAILED);
        } else if ("create_pr".equals(normalizedStep)) {
            run.setPrStatus(RunPublishStatus.FAILED);
        }
        run.setPublishErrorStep(normalizedStep);
        run.setErrorCode(TextUtil.trimToNull(errorCode) == null ? "PUBLISH_FAILED" : TextUtil.trimToNull(errorCode));
        run.setErrorMessage(TextUtil.trimToNull(errorMessage));
        run.setFinishedAt(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        appendAuditInternal(
                runId,
                null,
                null,
                "publish_failed",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf(
                        "step", normalizedStep,
                        "error_code", run.getErrorCode(),
                        "error_message", run.getErrorMessage()
                )
        );
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity markPublishCompleted(UUID runId) {
        RunEntity run = getRun(runId);
        if (run.getStatus() == RunStatus.CANCELLED) {
            return run;
        }
        run.setStatus(RunStatus.COMPLETED);
        run.setPublishStatus(RunPublishStatus.SUCCEEDED);
        if (run.getPublishMode() == RunPublishMode.PR) {
            run.setPushStatus(RunPublishStatus.SUCCEEDED);
            run.setPrStatus(RunPublishStatus.SUCCEEDED);
        } else if (run.getPublishMode() == RunPublishMode.BRANCH
                || run.getPublishMode() == RunPublishMode.DIRECT_PUSH) {
            run.setPushStatus(RunPublishStatus.SUCCEEDED);
            run.setPrStatus(RunPublishStatus.SKIPPED);
        } else {
            run.setPushStatus(RunPublishStatus.SKIPPED);
            run.setPrStatus(RunPublishStatus.SKIPPED);
        }
        run.setPublishErrorStep(null);
        run.setErrorCode(null);
        run.setErrorMessage(null);
        run.setFinishedAt(Instant.now());
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        hookDispatchService.dispatch(runId, WebhookEvent.PUBLISH_COMPLETED);
        appendAuditInternal(runId, null, null, AuditEvent.RUN_COMPLETED, ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf("terminal_status", RunStatus.COMPLETED.name().toLowerCase(Locale.ROOT)));
        return run;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void appendPublishAuditEvent(UUID runId, String eventType, Object payload) {
        appendAuditInternal(
                runId,
                null,
                null,
                eventType,
                ActorType.SYSTEM,
                "runtime",
                payload
        );
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RunEntity resetPublishForRetry(UUID runId, String actorId) {
        RunEntity run = getRun(runId);
        if (run.getStatus() != RunStatus.PUBLISH_FAILED && run.getStatus() != RunStatus.WAITING_PUBLISH) {
            return run;
        }
        String failedStep = run.getPublishErrorStep();
        run.setStatus(RunStatus.WAITING_PUBLISH);
        run.setPublishStatus(RunPublishStatus.PENDING);
        if (run.getPushStatus() == RunPublishStatus.FAILED) {
            run.setPushStatus(RunPublishStatus.PENDING);
        }
        if (run.getPrStatus() == RunPublishStatus.FAILED) {
            run.setPrStatus(RunPublishStatus.PENDING);
        }
        run.setPublishErrorStep(null);
        run.setErrorCode(null);
        run.setErrorMessage(null);
        run.setFinishedAt(null);
        runRepository.save(run);
        syncScheduleLastRunStatus(run);
        appendAuditInternal(
                runId,
                null,
                null,
                "publish_retry_requested",
                ActorType.HUMAN,
                TextUtil.trimToNull(actorId) == null ? "runtime" : TextUtil.trimToNull(actorId),
                jsonPayloads.mapOf("failed_step", failedStep)
        );
        return run;
    }

    private AuditEventEntity appendAuditInternal(
            UUID runId,
            UUID nodeExecutionId,
            UUID gateId,
            String eventType,
            ActorType actorType,
            String actorId,
            Object payload
    ) {
        long nextSequence = auditEventRepository.findFirstByRunIdOrderBySequenceNoDesc(runId)
                .map((event) -> event.getSequenceNo() + 1)
                .orElse(1L);
        AuditEventEntity event = AuditEventEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeExecutionId(nodeExecutionId)
                .gateId(gateId)
                .sequenceNo(nextSequence)
                .eventType(eventType)
                .eventTime(Instant.now())
                .actorType(actorType)
                .actorId(actorId)
                .payloadJson(payload == null ? null : jsonPayloads.toJson(payload))
                .build();
        AuditEventEntity saved = auditEventRepository.save(event);
        logAuditEvent(saved);
        WebhookEvent.fromAuditEvent(eventType)
                .ifPresent(webhookEvent -> hookDispatchService.dispatch(runId, webhookEvent));
        return saved;
    }

    private void syncScheduleLastRunStatus(RunEntity run) {
        UUID scheduleId = run.getScheduleId();
        if (scheduleId == null || run.getId() == null || run.getStatus() == null) {
            return;
        }
        runScheduleRepository.updateLastRunStatusIfLastRunMatches(
                scheduleId,
                run.getId(),
                run.getStatus().name().toLowerCase(Locale.ROOT),
                Instant.now()
        );
    }

    private void logAuditEvent(AuditEventEntity event) {
        log.info(
                "runtime_event seq={} run_id={} event_type={} actor_type={} actor_id={} node_execution_id={} gate_id={} payload={}",
                event.getSequenceNo(),
                event.getRunId(),
                event.getEventType(),
                event.getActorType().name().toLowerCase(Locale.ROOT),
                event.getActorId(),
                event.getNodeExecutionId(),
                event.getGateId(),
                event.getPayloadJson() == null ? "{}" : TextUtil.truncate(event.getPayloadJson(), 16000)
        );
    }

    private RunEntity getRun(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    private NodeExecutionEntity getNodeExecution(UUID runId, UUID executionId) {
        return nodeExecutionRepository.findByIdAndRunId(executionId, runId)
                .orElseThrow(() -> new NotFoundException("Node execution not found: " + executionId));
    }
}
