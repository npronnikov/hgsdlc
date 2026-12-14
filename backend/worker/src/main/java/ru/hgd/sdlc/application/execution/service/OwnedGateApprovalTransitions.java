package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.GateDecisionTxService;
import ru.hgd.sdlc.application.execution.GateInputTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.FrozenDiscussion;
import ru.hgd.sdlc.application.execution.command.GateApprovalTransitionCommand;
import ru.hgd.sdlc.application.execution.command.GateReworkTransitionCommand;
import ru.hgd.sdlc.application.execution.command.OwnedGateReworkCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputState.BlockedCommand;
import ru.hgd.sdlc.application.execution.support.GateApproveCommitService;
import ru.hgd.sdlc.application.execution.support.GateDecisionExecution;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.GateFinalizationIntent;
import ru.hgd.sdlc.application.execution.support.GateReviewOutcomeTxService;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

@Service
@RequiredArgsConstructor
public class OwnedGateApprovalTransitions {
    private final RunWorkerQueueRepository queue;
    private final ExecutionRunRepository runs;
    private final ExecutionGateInstanceRepository gates;
    private final ExecutionNodeExecutionRepository attempts;
    private final GateDecisionPolicyService gatePolicy;
    private final GateReviewOutcomeTxService reviewOutcomes;
    private final OwnedGateInputRepository pendingGates;
    private final OwnedGateInputTransitions guards;
    private final GateDecisionTxService decisions;
    private final GateInputTxService inputTransactions;
    private final ObjectMapper objectMapper;
    private final JsonPayloads json;

    @Transactional(readOnly = true)
    public Optional<PendingDecision> read(RunWork work, UUID gateId) {
        if (!guards.isCurrent(work, gateId)) {
            return Optional.empty();
        }
        var gate = gates.findById(gateId).orElseThrow(() -> new ConflictException("The pending Gate is missing"));
        return Optional.of(loadPending(work, gate));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean armRework(RunWork work, PendingDecision expected, OwnedGateReworkCommand command) {
        var locked = lockPending(work, expected);
        if (locked.isEmpty()) return false;
        var current = locked.get();
        if (!current.payload().has(GateFinalizationIntent.PAYLOAD_KEY)) {
            current.payload().set(GateFinalizationIntent.PAYLOAD_KEY, objectMapper.valueToTree(Map.of(
                    "kind", "worker_rework", "command_id", command.commandId(), "checkpoint", command.checkpoint())));
            current.gate().setPayloadJson(json.toJson(current.payload()));
            gates.save(current.gate());
        }
        return true;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordRestoredRepository(RunWork work, PendingDecision expected, String alias, String sha) {
        var locked = lockPending(work, expected);
        if (locked.isEmpty()) return;
        var current = locked.get();
        if (!(current.payload().get(GateFinalizationIntent.PAYLOAD_KEY) instanceof ObjectNode intent)
                || !isExpectedCheckpoint(current.entry(), alias, sha)) {
            throw new ConflictException("The restored repository does not match the accepted checkpoint");
        }
        var restored = intent.withObjectProperty(OwnedGateStopFinalization.RESTORED_REPOSITORIES);
        if (!restored.has(alias)) {
            restored.put(alias, sha);
            current.gate().setPayloadJson(json.toJson(current.payload()));
            gates.save(current.gate());
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean finishApproval(RunWork work, PendingDecision expected,
            GateApprovalTransitionCommand transition, GateDecisionExecution actor) {
        var locked = lockPending(work, expected)
                .filter(row -> row.gate().getResourceVersion() == transition.expectedGateVersion());
        return finishApplied(locked, work, current ->
                decisions.completeAcceptedGateApproval(current.run(), current.gate(), current.attempt(), transition, actor,
                        json.toJson(current.payload())));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordApprovalConflict(RunWork work, PendingDecision expected, Map<String, String> reviewHeads,
            Map<String, String> reviewTrees) {
        var locked = lockPending(work, expected);
        if (locked.isEmpty()) return;
        var current = locked.get();
        var gate = current.gate();
        var run = current.run();
        if (!pendingGates.clearPendingGate(work.runId(), gate.getId())) {
            throw new ConflictException("The pending Gate changed during application");
        }
        current.entry().put("status", "CONFLICT");
        current.entry().put("finished_at", Instant.now().toString());
        current.entry().put("code", "REVIEW_SNAPSHOT_CHANGED");
        current.payload().set(GateApproveCommitService.REVIEW_HEAD_SHAS, objectMapper.valueToTree(reviewHeads));
        current.payload().set(GateApproveCommitService.REVIEW_TREE_SHAS, objectMapper.valueToTree(reviewTrees));
        gate.setPayloadJson(json.toJson(current.payload()));
        if (gate.getStatus() == GateStatus.REVIEW_IN_PROGRESS) {
            gate.setStatus(GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION);
        }
        run.setStatus(RunStatus.WAITING_GATE);
        run.setQueuedAt(null);
        run.setQueuedReason(null);
        inputTransactions.saveGateRunState(run, gate, "gate_approval_unapplied", ru.hgd.sdlc.domain.execution.ActorType.SYSTEM,
                "runtime", Map.of("command_id", current.entry().path("command_id").asText(),
                        "code", "REVIEW_SNAPSHOT_CHANGED"));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean finishRework(RunWork work, PendingDecision expected,
            GateReworkTransitionCommand transition, GateDecisionExecution actor) {
        return finishApplied(lockPending(work, expected), work, current ->
                decisions.completeAcceptedGateRework(current.run(), current.gate(), current.attempt(), transition, actor,
                        json.toJson(current.payload())));
    }

    private boolean finishApplied(Optional<PendingDecision> locked, RunWork work, Consumer<PendingDecision> commit) {
        if (locked.isEmpty()) return false;
        var current = locked.get();
        if (!pendingGates.clearPendingGate(work.runId(), current.gate().getId())) {
            throw new ConflictException("The pending Gate changed during application");
        }
        current.entry().put("status", "APPLIED");
        current.entry().put("finished_at", Instant.now().toString());
        commit.accept(current);
        return true;
    }

    private Optional<PendingDecision> lockPending(RunWork work, PendingDecision expected) {
        UUID gateId = expected.gate().getId();
        if (!queue.lockForTransition(work, RunStatus.QUEUED)
                || pendingGates.pendingGateId(work.runId()).filter(gateId::equals).isEmpty()) {
            return Optional.empty();
        }
        var gate = gates.findByIdForUpdate(gateId).orElseThrow(() -> new ConflictException("The pending Gate is missing"));
        if (!pendingGates.lockAttempt(work.runId(), work.attemptId())) {
            return Optional.empty();
        }
        var current = loadPending(work, gate);
        return current.entry().equals(expected.entry()) ? Optional.of(current) : Optional.empty();
    }

    private PendingDecision loadPending(RunWork work, GateInstanceEntity gate) {
        var run = runs.findById(work.runId()).orElseThrow(() -> new ConflictException("The pending Run is missing"));
        boolean input = gate.getGateKind() == GateKind.HUMAN_INPUT;
        boolean waiting = input ? gate.getStatus() == GateStatus.AWAITING_INPUT || gate.getStatus() == GateStatus.FAILED_VALIDATION
                : gate.getGateKind() == GateKind.HUMAN_APPROVAL
                    && (HumanApprovalContract.isAssigneePhase(gate.getStatus()) || gate.getStatus() == GateStatus.REVIEW_IN_PROGRESS);
        if (run.getResourceVersion() != work.resourceVersion() || run.getStatus() != RunStatus.QUEUED
                || run.getClearedAt() != null || !run.getId().equals(gate.getRunId())
                || !work.nodeId().equals(gate.getNodeId()) || !Objects.equals(work.attemptId(), gate.getNodeExecutionId())
                || gate.getClosedAt() != null || !waiting) {
            throw new ConflictException("The pending approval no longer matches the Run");
        }
        var attempt = attempts.findByIdAndRunId(work.attemptId(), run.getId())
                .filter(row -> row.getStatus() == NodeExecutionStatus.WAITING_GATE
                        && (input ? NodeKind.HUMAN_INPUT : NodeKind.HUMAN_APPROVAL).equals(row.getNodeKind())
                        && work.nodeId().equals(row.getNodeId()))
                .orElseThrow(() -> new ConflictException("The pending approval attempt no longer matches the Run"));

        JsonNode snapshot = json.parse(gate.getPayloadJson(), JsonNode.class);
        if (!(snapshot instanceof ObjectNode payload) || !payload.path("worker_commands").isArray()) {
            throw new BlockedCommand(null, "INVALID_GATE_COMMAND");
        }
        var entries = new ArrayList<ObjectNode>();
        for (var entry : payload.path("worker_commands")) {
            if (entry instanceof ObjectNode command && "ACCEPTED".equals(command.path("status").asText())) {
                entries.add(command);
            }
        }
        if (entries.size() != 1) {
            throw new BlockedCommand(null, "INVALID_GATE_COMMAND");
        }
        var entry = entries.getFirst();
        String id = entry.path("command_id").asText(null);
        var schemaVersion = entry.path("schema_version");
        if (!schemaVersion.isIntegralNumber() || !schemaVersion.canConvertToInt() || schemaVersion.intValue() != 1) {
            throw new BlockedCommand(id, "UNSUPPORTED_SCHEMA_VERSION");
        }
        boolean review = "REVIEW_OUTCOME".equals(entry.path("kind").asText());
        if (review != (gate.getStatus() == GateStatus.REVIEW_IN_PROGRESS)) {
            throw new BlockedCommand(id, "INVALID_GATE_COMMAND");
        }
        String verdict = review ? entry.path("verdict").asText() : entry.path("kind").asText();
        String route = switch (verdict) {
            case "APPROVE" -> TransitionName.ON_APPROVE;
            case "REWORK" -> TransitionName.ON_REWORK;
            default -> throw new BlockedCommand(id, "UNSUPPORTED_COMMAND_KIND");
        };
        if (input && !TransitionName.ON_REWORK.equals(route)) {
            throw new BlockedCommand(id, "UNSUPPORTED_COMMAND_KIND");
        }
        if (review) {
            validateQueuedReview(run, gate, entry, id, verdict);
        } else if (entry.hasNonNull("review_execution")) {
            throw new BlockedCommand(id, "INVALID_GATE_COMMAND");
        }
        var node = gatePolicy.requireNode(gatePolicy.parseFlowSnapshot(run), work.nodeId());
        var intent = payload.get(GateFinalizationIntent.PAYLOAD_KEY);
        int gateUpdates = 1;
        if (intent != null) {
            if (!TransitionName.ON_REWORK.equals(route) || !"worker_rework".equals(intent.path("kind").asText())
                    || !entry.path("command_id").equals(intent.path("command_id"))
                    || !entry.path("checkpoint").equals(intent.path("checkpoint"))) {
                throw new BlockedCommand(id, "INVALID_GATE_COMMAND");
            }
            var restored = intent.path(OwnedGateStopFinalization.RESTORED_REPOSITORIES);
            if (!restored.isMissingNode() && !restored.isObject()) {
                throw new BlockedCommand(id, "INVALID_GATE_COMMAND");
            }
            for (var proof : restored.properties()) {
                if (!proof.getValue().isTextual()
                        || !isExpectedCheckpoint(entry, proof.getKey(), proof.getValue().textValue())) {
                    throw new BlockedCommand(id, "INVALID_GATE_COMMAND");
                }
            }
            gateUpdates = 2 + restored.size();
        }
        if (id == null || !entry.hasNonNull("accepted_at") || !entry.hasNonNull("actor_id")
                || !entry.hasNonNull("actor_username") || !entry.hasNonNull("request")
                || !run.getId().toString().equals(entry.path("run_id").asText())
                || !gate.getId().toString().equals(entry.path("gate_id").asText())
                || !attempt.getId().toString().equals(entry.path("attempt_id").asText())
                || !sameVersion(entry, "expected_run_version", run.getResourceVersion() - 1)
                || !sameVersion(entry, "expected_gate_version", gate.getResourceVersion() - gateUpdates)
                || !sameVersion(entry, "expected_attempt_version", attempt.getResourceVersion())
                || !entry.hasNonNull("target_node_id")
                || !entry.path("target_node_id").asText().equals(node.getHandlerTransition(route))) {
            throw new BlockedCommand(id, "INVALID_GATE_COMMAND");
        }
        return new PendingDecision(run, gate, attempt, node, payload, entry, route);
    }

    private boolean isExpectedCheckpoint(ObjectNode entry, String alias, String sha) {
        for (var repo : entry.path("checkpoint").path("repositories")) {
            if (alias.equals(repo.path("alias").asText()) && sha.equals(repo.path("commitSha").asText())) {
                return true;
            }
        }
        return false;
    }

    private void validateQueuedReview(RunEntity run, GateInstanceEntity gate, ObjectNode entry, String commandId,
            String verdict) {
        var storedExecution = entry.path("review_execution");
        GateDecisionExecution execution;
        try {
            execution = objectMapper.treeToValue(storedExecution, GateDecisionExecution.class);
        } catch (com.fasterxml.jackson.core.JsonProcessingException malformed) {
            throw new BlockedCommand(commandId, "INVALID_GATE_COMMAND");
        }
        if (execution == null || execution.cycleId() == null) {
            throw new BlockedCommand(commandId, "INVALID_GATE_COMMAND");
        }
        var outcome = reviewOutcomes.readQueuedOutcome(gate, run, execution.cycleId());
        var recordedRequest = json.parse(outcome.initialDecisionPayloadJson(), JsonNode.class);
        if ("REWORK".equals(verdict) && recordedRequest instanceof ObjectNode rework) {
            var frozen = rework.remove(FrozenDiscussion.FIELD);
            // Legacy cycles freeze their rework text when accepting the unanimous outcome.
            if (!entry.path("discussion").isObject()
                    || (frozen != null && !frozen.isNull() && !frozen.equals(entry.path("discussion")))) {
                throw new BlockedCommand(commandId, "INVALID_GATE_COMMAND");
            }
        }
        if (!outcome.verdict().name().equals(verdict) || !execution.equals(outcome.execution())
                || !entry.path("request").equals(recordedRequest)) {
            throw new BlockedCommand(commandId, "INVALID_GATE_COMMAND");
        }
    }

    private boolean sameVersion(JsonNode entry, String key, long version) {
        var value = entry.path(key);
        return value.isIntegralNumber() && value.canConvertToLong() && value.longValue() == version;
    }

    public record PendingDecision(RunEntity run, GateInstanceEntity gate, NodeExecutionEntity attempt, NodeModel node,
                                  ObjectNode payload, ObjectNode entry, String route) {}
}
