package ru.hgd.sdlc.application.execution;

import jakarta.persistence.OptimisticLockException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.webhook.port.in.NotificationDispatch;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

@Service
public class GateTxService {
    private static final Logger log = LoggerFactory.getLogger(GateTxService.class);

    private final HumanApprovalContract approvalContract;
    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionGateInstanceRepository gateInstanceRepository;
    private final ExecutionAuditEventRepository auditEventRepository;
    private final JsonPayloads jsonPayloads;
    private final NotificationDispatch hookDispatcher;
    private RunWorkerQueueRepository workerQueue;

    @org.springframework.beans.factory.annotation.Autowired
    void setWorkerQueue(RunWorkerQueueRepository workerQueue) {
        this.workerQueue = workerQueue;
    }


    public GateTxService(
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ExecutionGateInstanceRepository gateInstanceRepository,
            ExecutionAuditEventRepository auditEventRepository,
            JsonPayloads jsonPayloads,
            NotificationDispatch hookDispatcher,
            HumanApprovalContract approvalContract
    ) {
        this.approvalContract = approvalContract;
        this.runRepository = runRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.gateInstanceRepository = gateInstanceRepository;
        this.auditEventRepository = auditEventRepository;
        this.jsonPayloads = jsonPayloads;
        this.hookDispatcher = hookDispatcher;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateInstanceEntity openGate(
            UUID runId,
            UUID executionId,
            String nodeId,
            GateKind gateKind,
            GateStatus initialStatus,
            String assigneeRole,
            String payloadJson
    ) {
        var run = lockRunForGateChange(runId);
        return openGate(run, executionId, nodeId, gateKind, initialStatus, assigneeRole, payloadJson);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean openOwnedHumanGate(RunWork work, GateKind kind, String assigneeRole, String payloadJson) {
        GateStatus initialStatus = switch (kind) {
            case HUMAN_INPUT -> GateStatus.AWAITING_INPUT;
            case HUMAN_APPROVAL -> GateStatus.AWAITING_ASSIGNEE_DECISION;
            default -> throw new ConflictException("The Gate requires a different opening path");
        };
        if (work.attemptId() == null || !workerQueue.lockForTransition(work, RunStatus.RUNNING)) {
            return false;
        }
        var run = getRun(work.runId());
        var attempt = getNodeExecution(work.runId(), work.attemptId());
        if (attempt.getStatus() != NodeExecutionStatus.RUNNING
                || !kind.name().toLowerCase(Locale.ROOT).equals(attempt.getNodeKind())) {
            return false;
        }
        openGate(run, work.attemptId(), work.nodeId(), kind, initialStatus, assigneeRole, payloadJson);
        return true;
    }

    private GateInstanceEntity openGate(RunEntity run, UUID executionId, String nodeId, GateKind gateKind,
            GateStatus initialStatus, String assigneeRole, String payloadJson) {
        UUID runId = run.getId();
        if (gateKind == GateKind.HUMAN_APPROVAL) {
            approvalContract.requireRun(run);
            approvalContract.requireGate(GateInstanceEntity.builder().payloadJson(payloadJson).assigneeRole(assigneeRole).build());
            if (initialStatus != GateStatus.AWAITING_ASSIGNEE_DECISION) {
                throw new ConflictException("New approval gates must open in the initial assignee phase");
            }
        }
        NodeExecutionEntity execution = getNodeExecution(runId, executionId);
        execution.setStatus(NodeExecutionStatus.WAITING_GATE);
        nodeExecutionRepository.save(execution);

        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeExecutionId(executionId)
                .nodeId(nodeId)
                .gateKind(gateKind)
                .status(initialStatus)
                .assigneeRole(assigneeRole)
                .payloadJson(payloadJson)
                .openedAt(Instant.now())
                .build();
        gateInstanceRepository.save(gate);

        run.setStatus(RunStatus.WAITING_GATE);
        runRepository.save(run);

        appendAuditInternal(
                runId,
                executionId,
                gate.getId(),
                "gate_opened",
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf(
                        "gate_kind", gateKind.name().toLowerCase(Locale.ROOT),
                        "assignee_role", assigneeRole
                )
        );
        return gate;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateInstanceEntity markGateValidationFailed(
            UUID runId,
            UUID gateId,
            UUID nodeExecutionId,
            String comment,
            List<String> validationErrors
    ) {
        lockRunForGateChange(runId);
        var gate = gateInstanceRepository.findByIdForUpdate(gateId)
                .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        if (!runId.equals(gate.getRunId()) || !nodeExecutionId.equals(gate.getNodeExecutionId())
                || (gate.getStatus() != GateStatus.AWAITING_INPUT && gate.getStatus() != GateStatus.FAILED_VALIDATION)) {
            throw new ConflictException("Gate is no longer accepting input for this attempt");
        }
        Map<String, Object> payload = jsonPayloads.parseMap(gate.getPayloadJson());
        payload.put("comment", comment);
        payload.put("validation_errors", validationErrors);
        gate.setStatus(GateStatus.FAILED_VALIDATION);
        gate.setPayloadJson(mergePayload(gate, payload));
        gateInstanceRepository.save(gate);
        appendAuditInternal(
                runId,
                nodeExecutionId,
                gateId,
                AuditEvent.NODE_VALIDATION_FAILED,
                ActorType.SYSTEM,
                "runtime",
                Map.of("errors", validationErrors)
        );
        return gate;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateInstanceEntity approveGate(GateApprovalCommand command) {
        RunEntity run = getRun(command.runId());
        GateInstanceEntity gate = getGate(command.gateId());
        NodeExecutionEntity execution = getNodeExecution(command.runId(), command.nodeExecutionId());
        validateGateApprovalContext(command, run, gate, execution);

        try {
            gate.setStatus(GateStatus.APPROVED);
            gate.setClosedAt(Instant.now());
            gate.setPayloadJson(mergePayload(gate, jsonPayloads.mapOf(
                    "comment", command.comment(),
                    "reviewed_artifact_version_ids", command.reviewedArtifactVersionIds() == null
                            ? List.of()
                            : command.reviewedArtifactVersionIds()
            )));
            gateInstanceRepository.save(gate);
            appendAuditInternal(
                    command.runId(),
                    command.nodeExecutionId(),
                    command.gateId(),
                    AuditEvent.GATE_APPROVED,
                    ActorType.HUMAN,
                    command.actorId(),
                    jsonPayloads.mapOf(
                            "comment", command.comment(),
                            "reviewed_artifact_version_ids", command.reviewedArtifactVersionIds() == null
                                    ? List.of()
                                    : command.reviewedArtifactVersionIds()
                    )
            );
            runRepository.flush();
            return gate;
        } catch (OptimisticLockingFailureException | OptimisticLockException ex) {
            throw new ConflictException("Gate approval conflicted with another update");
        }
    }

    private String mergePayload(GateInstanceEntity gate, Map<String, Object> updates) {
        Map<String, Object> payload = new LinkedHashMap<>(jsonPayloads.parseMap(gate.getPayloadJson()));
        updates.forEach((key, value) -> {
            if (!"worker_commands".equals(key)) {
                payload.put(key, value);
            }
        });
        return jsonPayloads.toJson(payload);
    }

    private void validateGateApprovalContext(
            GateApprovalCommand command,
            RunEntity run,
            GateInstanceEntity gate,
            NodeExecutionEntity execution
    ) {
        if (run.getStatus() != RunStatus.WAITING_GATE) {
            throw new ConflictException("Gate approval is allowed only for waiting-gate runs");
        }
        if (!Objects.equals(gate.getRunId(), command.runId())) {
            throw new ConflictException("Gate does not belong to run");
        }
        if (gate.getGateKind() != GateKind.HUMAN_APPROVAL) {
            throw new ConflictException("Gate is not human approval");
        }
        if (gate.getResourceVersion() != command.expectedGateVersion()) {
            throw new ConflictException("expected_gate_version mismatch");
        }
        if (!HumanApprovalContract.isAssigneePhase(command.expectedGateStatus())
                || gate.getStatus() != command.expectedGateStatus()) {
            throw new ConflictException("Gate is not awaiting decision");
        }
        if (!Objects.equals(gate.getNodeExecutionId(), command.nodeExecutionId())) {
            throw new ConflictException("Gate does not belong to node execution");
        }
        if (!Objects.equals(gate.getNodeId(), command.nodeId())) {
            throw new ConflictException("Gate node changed during approval");
        }
        if (!Objects.equals(execution.getRunId(), command.runId())) {
            throw new ConflictException("Node execution does not belong to run");
        }
        if (!Objects.equals(gate.getNodeId(), execution.getNodeId())) {
            throw new ConflictException("Gate and node execution node mismatch");
        }
        if (!Objects.equals(run.getCurrentNodeId(), gate.getNodeId())) {
            throw new ConflictException("Run is not waiting at the gate node");
        }
        if (!NodeKind.HUMAN_APPROVAL.equals(execution.getNodeKind())) {
            throw new ConflictException("Node execution is not human approval");
        }
        if (execution.getStatus() != NodeExecutionStatus.WAITING_GATE) {
            throw new ConflictException("Node execution is not waiting at gate");
        }
        approvalContract.requireRun(run);
        approvalContract.requireGate(gate);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void confirmCommentContext(UUID runId, UUID gateId, String signature,
            ru.hgd.sdlc.application.execution.support.GateReviewCommentContextSnapshot.ConfirmedSelection proof,
            java.util.function.BiConsumer<RunEntity, GateInstanceEntity> requireWritable) {
        if (proof.visualContext() != null) {
            throw new ConflictException("Visual context requires owner confirmation");
        }
        var run = lockRunForGateChange(runId);
        var gate = gateInstanceRepository.findByIdForUpdate(gateId).filter(current -> runId.equals(current.getRunId()))
                .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        requireWritable.accept(run, gate);
        persistCommentProof(gate, signature, proof);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void confirmOwnedVisualCommentContext(RunWork fence, UUID gateId, String signature,
            ru.hgd.sdlc.application.execution.support.GateReviewCommentContextSnapshot.ConfirmedSelection proof,
            java.util.function.BiConsumer<RunEntity, GateInstanceEntity> requireWritable) {
        if (fence.attemptId() == null || workerQueue == null || !workerQueue.lockForTransition(fence, RunStatus.WAITING_GATE)) {
            throw new ConflictException("The Run owner or active gate changed during visual confirmation");
        }
        var run = getRun(fence.runId());
        var gate = gateInstanceRepository.findByIdForUpdate(gateId)
                .filter(current -> fence.runId().equals(current.getRunId())
                        && fence.attemptId().equals(current.getNodeExecutionId())
                        && Objects.equals(fence.nodeId(), current.getNodeId())
                        && current.getGateKind() == GateKind.HUMAN_APPROVAL)
                .orElseThrow(() -> new ConflictException("The active visual review gate has changed"));
        requireWritable.accept(run, gate);
        persistCommentProof(gate, signature, proof);
    }

    private void persistCommentProof(GateInstanceEntity gate, String signature,
            ru.hgd.sdlc.application.execution.support.GateReviewCommentContextSnapshot.ConfirmedSelection proof) {
        var payload = jsonPayloads.parse(gate.getPayloadJson(), com.fasterxml.jackson.databind.JsonNode.class);
        if (!(payload instanceof com.fasterxml.jackson.databind.node.ObjectNode object)) {
            throw new ConflictException("Gate payload is not available");
        }
        String key = ru.hgd.sdlc.application.execution.support.GateReviewCommentContextSnapshot.PAYLOAD_KEY;
        if (!object.has(key)) object.putObject(key);
        if (!(object.get(key) instanceof com.fasterxml.jackson.databind.node.ObjectNode contexts)) {
            throw new ConflictException("Confirmed comment contexts have an invalid format");
        }
        if (!contexts.has(signature)) {
            contexts.set(signature, jsonPayloads.parse(jsonPayloads.toJson(proof), com.fasterxml.jackson.databind.JsonNode.class));
            gate.setPayloadJson(jsonPayloads.toJson(object));
            gateInstanceRepository.save(gate);
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public long persistReviewBaseline(
            UUID gateId,
            long expectedResourceVersion,
            Map<String, Object> payload
    ) {
        GateInstanceEntity gate = gateInstanceRepository.findByIdForUpdate(gateId)
                .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        if (gate.getResourceVersion() != expectedResourceVersion) {
            throw new ConflictException("expected_gate_version mismatch");
        }
        String payloadJson = mergePayload(gate, payload);
        if (Objects.equals(gate.getPayloadJson(), payloadJson)) {
            return expectedResourceVersion;
        }
        gate.setPayloadJson(payloadJson);
        gateInstanceRepository.save(gate);
        return expectedResourceVersion + 1;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateInstanceEntity startTakeover(
            UUID runId,
            UUID gateId,
            UUID nodeExecutionId,
            long expectedResourceVersion,
            Map<String, Object> payload
    ) {
        GateInstanceEntity gate = getGate(gateId);
        if (gate.getResourceVersion() != expectedResourceVersion) {
            throw new ConflictException("expected_gate_version mismatch");
        }
        if (!HumanApprovalContract.isAssigneePhase(gate.getStatus())) {
            throw new ConflictException("Gate is not awaiting decision");
        }
        Map<String, Object> takeover = new LinkedHashMap<>(payload);
        takeover.put("takeover", Map.of("origin_approval_phase", gate.getStatus().name()));
        gate.setStatus(GateStatus.TAKEOVER_IN_PROGRESS);
        gate.setPayloadJson(mergePayload(gate, takeover));
        gateInstanceRepository.save(gate);
        return gate;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateInstanceEntity completeTakeover(
            UUID runId,
            UUID gateId,
            UUID nodeExecutionId,
            Map<String, Object> payload
    ) {
        GateInstanceEntity gate = getGate(gateId);
        if (gate.getStatus() != GateStatus.TAKEOVER_IN_PROGRESS) {
            throw new ConflictException("Gate is not in takeover");
        }
        gate.setStatus(GateStatus.APPROVED);
        gate.setClosedAt(Instant.now());
        gate.setPayloadJson(mergePayload(gate, payload));
        gateInstanceRepository.save(gate);
        return gate;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public GateInstanceEntity requestRework(
            UUID runId,
            UUID gateId,
            UUID nodeExecutionId,
            String actorId,
            String mode,
            String comment,
            String instruction,
            String sessionPolicyRequested,
            String sessionPolicyEffective,
            List<UUID> reviewedArtifactVersionIds
    ) {
        GateInstanceEntity gate = getGate(gateId);
        if (!Objects.equals(gate.getRunId(), runId) || !Objects.equals(gate.getNodeExecutionId(), nodeExecutionId)) {
            throw new ConflictException("Gate does not belong to the decision context");
        }
        if (gate.getGateKind() == GateKind.HUMAN_APPROVAL) {
            if (!HumanApprovalContract.isAssigneePhase(gate.getStatus())) {
                throw new ConflictException("Direct rework is unavailable during review");
            }
            approvalContract.requireRun(getRun(runId));
            approvalContract.requireGate(gate);
        } else if (gate.getGateKind() != GateKind.HUMAN_INPUT
                || (gate.getStatus() != GateStatus.AWAITING_INPUT && gate.getStatus() != GateStatus.FAILED_VALIDATION)) {
            throw new ConflictException("Gate is not accepting rework");
        }
        gate.setStatus(GateStatus.REWORK_REQUESTED);
        gate.setClosedAt(Instant.now());
        gate.setPayloadJson(mergePayload(gate, jsonPayloads.mapOf(
                "mode", mode,
                "comment", comment,
                "instruction", instruction,
                "session_policy_requested", sessionPolicyRequested,
                "session_policy_effective", sessionPolicyEffective,
                "reviewed_artifact_version_ids", reviewedArtifactVersionIds == null ? List.of() : reviewedArtifactVersionIds
        )));
        gateInstanceRepository.save(gate);
        appendAuditInternal(
                runId,
                nodeExecutionId,
                gateId,
                AuditEvent.GATE_REWORK_REQUESTED,
                ActorType.HUMAN,
                actorId,
                jsonPayloads.mapOf(
                        "mode", mode,
                        "comment", comment,
                        "instruction", instruction,
                        "session_policy_requested", sessionPolicyRequested,
                        "session_policy_effective", sessionPolicyEffective,
                        "reviewed_artifact_version_ids", reviewedArtifactVersionIds == null ? List.of() : reviewedArtifactVersionIds
                )
        );
        return gate;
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
        AuditEventEntity event = AuditEventEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeExecutionId(nodeExecutionId)
                .gateId(gateId)
                .eventType(eventType)
                .eventTime(Instant.now())
                .actorType(actorType)
                .actorId(actorId)
                .payloadJson(payload == null ? null : jsonPayloads.toJson(payload))
                .build();
        AuditEventEntity saved = auditEventRepository.save(event);
        logAuditEvent(saved);
        WebhookEvent.fromAuditEvent(eventType)
                .ifPresent(webhookEvent -> hookDispatcher.dispatch(runId, webhookEvent));
        return saved;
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

    public record GateApprovalCommand(
            UUID runId,
            UUID gateId,
            UUID nodeExecutionId,
            String nodeId,
            long expectedGateVersion,
            GateStatus expectedGateStatus,
            String actorId,
            String comment,
            List<UUID> reviewedArtifactVersionIds
    ) {
    }

    private RunEntity lockRunForGateChange(UUID runId) {
        var run = runRepository.findByIdForUpdate(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
        if (run.getStatus().isStoppingOrCancelled()) {
            throw new ConflictException("Gate changes are unavailable after Stop");
        }
        return run;
    }

    private RunEntity getRun(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    private NodeExecutionEntity getNodeExecution(UUID runId, UUID executionId) {
        return nodeExecutionRepository.findByIdAndRunId(executionId, runId)
                .orElseThrow(() -> new NotFoundException("Node execution not found: " + executionId));
    }

    private GateInstanceEntity getGate(UUID gateId) {
        return gateInstanceRepository.findById(gateId)
                .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
    }
}
