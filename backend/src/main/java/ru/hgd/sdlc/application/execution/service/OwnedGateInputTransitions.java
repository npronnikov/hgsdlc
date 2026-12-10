package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.OwnedGateInputCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.GateFinalizationIntent;
import ru.hgd.sdlc.application.execution.support.GateStepSummaryBuilder;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OwnedGateInputTransitions {
    private final RunWorkerQueueRepository queue;
    private final ExecutionRunRepository runs;
    private final ExecutionGateInstanceRepository gates;
    private final ExecutionNodeExecutionRepository attempts;
    private final ExecutionAuditEventRepository audits;
    private final OwnedGateInputRepository inputs;
    private final GateDecisionPolicyService gatePolicy;
    private final GateStepSummaryBuilder summaries;
    private final RunStateTxService state;
    private final AuditTxService audit;
    private final ObjectMapper objectMapper;
    private final JsonPayloads json;

    @Transactional(readOnly = true)
    public Optional<PendingInput> read(RunWork work, UUID gateId) {
        if (!isCurrent(work, gateId)) {
            return Optional.empty();
        }
        var gate = gates.findById(gateId).orElseThrow(() -> new ConflictException("The pending Gate is missing"));
        return Optional.of(loadPending(work, gate, RunStatus.QUEUED));
    }

    @Transactional(readOnly = true)
    public PendingInput readForStop(RunWork work, UUID gateId) {
        var gate = gates.findById(gateId).orElseThrow(() -> new ConflictException("The pending Gate is missing"));
        return loadPending(work, gate, RunStatus.STOPPING);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean finishStop(RunWork work, Optional<StoppedInput> observation) {
        if (!queue.lockForTransition(work, RunStatus.STOPPING)) {
            return false;
        }
        var gateId = inputs.pendingGateId(work.runId());
        var run = runs.findById(work.runId()).orElseThrow(() -> new ConflictException("The stopping Run is missing"));
        if (gateId.isPresent()) {
            var captured = observation.filter(item -> gateId.get().equals(item.gateId()));
            if (captured.isEmpty()) {
                return false;
            }
            finishStoppedCommand(run, captured.get());
        }
        state.completeOwnedStop(run, work.workerId());
        return true;
    }

    private void finishStoppedCommand(RunEntity run, StoppedInput observation) {
        var gate = gates.findByIdForUpdate(observation.gateId())
                .filter(row -> run.getId().equals(row.getRunId())
                        && (row.getGateKind() == GateKind.HUMAN_INPUT || row.getGateKind() == GateKind.HUMAN_APPROVAL))
                .orElseThrow(() -> new ConflictException("The pending Gate no longer matches the Run"));
        boolean input = gate.getGateKind() == GateKind.HUMAN_INPUT;
        String auditType = input ? "gate_input_cancelled" : "gate_approval_cancelled";
        var auditDetails = input
                ? json.mapOf("command_id", observation.commandId(), "file_outcomes_issue", observation.issue())
                : json.mapOf("repository_outcomes_issue", "GATE_APPROVAL_OUTCOMES_UNAVAILABLE");
        var snapshot = readPayload(gate);
        if (snapshot.isPresent()) {
            var payload = snapshot.get();
            for (var entry : acceptedEntries(payload)) {
                if (observation.commandId() == null
                        || observation.commandId().equals(entry.path("command_id").asText(null))) {
                    entry.put("status", "CANCELLED");
                    entry.put("finished_at", Instant.now().toString());
                    if (isRework(entry)) {
                        var outcomes = stoppedReworkRepositories(payload, entry);
                        entry.set("repository_outcomes", outcomes);
                        auditType = "gate_rework_cancelled";
                        auditDetails = json.mapOf("command_id", entry.path("command_id").asText(null),
                                "repository_outcomes", outcomes);
                    } else if (input) {
                        entry.set("file_outcomes", fileOutcomes(observation.files()));
                        if (observation.issue() != null) {
                            entry.put("file_outcomes_issue", observation.issue());
                        }
                    } else {
                        entry.put("repository_outcomes_issue", "GATE_APPROVAL_OUTCOMES_UNAVAILABLE");
                    }
                }
            }
            gate.setPayloadJson(json.toJson(payload));
            gates.save(gate);
        }
        clearPending(run, gate);
        audit.appendAuditInCurrentTransaction(run.getId(), gate.getNodeExecutionId(), gate.getId(), auditType,
                ActorType.SYSTEM, "runtime", auditDetails);
    }

    private boolean isRework(ObjectNode entry) {
        String kind = entry.path("kind").asText();
        return "REWORK".equals(kind) || ("REVIEW_OUTCOME".equals(kind) && "REWORK".equals(entry.path("verdict").asText()));
    }

    private ObjectNode stoppedReworkRepositories(ObjectNode payload, ObjectNode entry) {
        var outcomes = objectMapper.createObjectNode();
        var intent = payload.path(GateFinalizationIntent.PAYLOAD_KEY);
        boolean armed = "worker_rework".equals(intent.path("kind").asText())
                && entry.path("command_id").equals(intent.path("command_id"));
        boolean keepChanges = entry.path("effective_request").path("keepChanges").asBoolean();
        var restored = intent.path(OwnedGateApprovalTransitions.RESTORED_REPOSITORIES);
        for (var repo : entry.path("checkpoint").path("repositories")) {
            String alias = repo.path("alias").asText();
            String outcome = "UNKNOWN";
            if (keepChanges) {
                outcome = "NOT_REQUESTED";
            } else if (intent.isMissingNode()) {
                outcome = "NOT_STARTED";
            } else if (armed && restored.hasNonNull(alias) && restored.path(alias).equals(repo.path("commitSha"))) {
                outcome = "RESTORED";
            }
            outcomes.put(alias, outcome);
        }
        return outcomes;
    }

    public boolean isCurrent(RunWork work, UUID gateId) {
        return queue.findOwnedRun(new Identity(work.workerId(), work.incarnationId()), work.runId())
                .filter(row -> row.status() == RunStatus.QUEUED && work.equals(row.fence())).isPresent()
                && inputs.pendingGateId(work.runId()).filter(gateId::equals).isPresent();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean finishApplied(RunWork work, OwnedGateInputCommand expected, List<AppliedFile> files) {
        var locked = lockPending(work, expected);
        if (locked.isEmpty()) {
            return false;
        }
        var current = locked.get();
        var run = current.run();
        var gate = current.gate();
        var node = current.node();
        String target = TextUtil.trimToNull(node.getHandlerTransition(TransitionName.ON_SUBMIT));
        var flow = gatePolicy.parseFlowSnapshot(run);
        if (target == null || flow.getNodes().stream().noneMatch(candidate -> target.equals(candidate.getId()))) {
            throw new ConflictException("The input transition is missing from the Run snapshot");
        }
        for (var file : files) {
            audit.recordArtifactVersionInCurrentTransaction(run.getId(), current.attempt().getId(), node.getId(),
                    file.artifactKey(), file.path().toString(), ArtifactScope.RUN, ArtifactKind.HUMAN_INPUT,
                    file.sha256(), file.size());
        }

        var payload = current.payload();
        current.entry().put("status", "APPLIED");
        current.entry().put("finished_at", Instant.now().toString());
        payload.put("comment", expected.comment());
        clearPending(run, gate);
        var summary = summaries.buildGateSubmitStepSummary(node, current.attempt(), expected.comment());
        state.completeAcceptedGateInput(run, gate, current.attempt(), target, expected.actorId().toString(),
                expected.comment(), json.toJson(summary), json.toJson(payload));
        return true;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean returnToGate(RunWork work, OwnedGateInputCommand expected, String outcome,
            List<FileObservation> observations, List<String> errors) {
        var locked = lockPending(work, expected);
        if (locked.isEmpty()) {
            return false;
        }
        var current = locked.get();
        var gate = current.gate();
        var run = current.run();
        var payload = current.payload();
        current.entry().put("status", outcome);
        current.entry().put("finished_at", Instant.now().toString());
        current.entry().set("file_outcomes", fileOutcomes(observations));
        current.entry().set("errors", objectMapper.valueToTree(errors));
        for (var artifact : payload.path("human_input_artifacts")) {
            for (var observed : observations) {
                if (observed.workspacePath().equals(artifact.path("workspace_path").asText())
                        && artifact instanceof ObjectNode item) {
                    item.put("expected_previous_sha", observed.sha256());
                    item.put("content", observed.displayedContent());
                }
            }
        }
        gate.setPayloadJson(json.toJson(payload));
        if ("INVALID".equals(outcome)) {
            gate.setStatus(GateStatus.FAILED_VALIDATION);
        }
        gates.save(gate);
        clearPending(run, gate);
        run.setStatus(RunStatus.WAITING_GATE);
        run.setQueuedAt(null);
        run.setQueuedReason(null);
        state.saveGateRunState(run, gate, "gate_input_unapplied", ActorType.SYSTEM, "runtime",
                Map.of("command_id", expected.commandId(), "outcome", outcome));
        return true;
    }

    private JsonNode fileOutcomes(List<FileObservation> observations) {
        return objectMapper.valueToTree(observations.stream()
                .map(item -> json.mapOf("workspace_path", item.workspacePath(), "sha256", item.sha256(),
                        "status", item.status())).toList());
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void reportBlocked(RunWork work, UUID gateId, BlockedCommand failure) {
        if (!queue.lockForTransition(work, RunStatus.QUEUED)
                || inputs.pendingGateId(work.runId()).filter(gateId::equals).isEmpty()) {
            return;
        }
        String id = failure.commandId();
        Map<String, Object> metadata = json.mapOf("command_id", id, "code", failure.code(),
                "supported_schema_versions", List.of(1));
        boolean recorded = audits.findByRunIdOrderBySequenceNoAsc(work.runId()).stream()
                .filter(event -> Objects.equals(gateId, event.getGateId())
                        && "gate_worker_command_blocked".equals(event.getEventType()))
                .anyMatch(event -> {
                    var previous = json.parseMap(event.getPayloadJson());
                    return Objects.equals(id, previous.get("command_id")) && failure.code().equals(previous.get("code"));
                });
        if (!recorded) {
            audit.appendAuditInCurrentTransaction(work.runId(), work.attemptId(), gateId,
                    "gate_worker_command_blocked", ActorType.SYSTEM, "runtime", metadata);
        }
    }

    private Optional<PendingInput> lockPending(RunWork work, OwnedGateInputCommand expected) {
        if (!queue.lockForTransition(work, RunStatus.QUEUED)
                || inputs.pendingGateId(work.runId()).filter(expected.gateId()::equals).isEmpty()) {
            return Optional.empty();
        }
        var gate = gates.findByIdForUpdate(expected.gateId())
                .orElseThrow(() -> new ConflictException("The pending Gate is missing"));
        if (!inputs.lockAttempt(work.runId(), work.attemptId())) {
            return Optional.empty();
        }
        var pending = loadPending(work, gate, RunStatus.QUEUED);
        if (!pending.command().equals(expected)) {
            return Optional.empty();
        }
        return Optional.of(pending);
    }

    private PendingInput loadPending(RunWork work, GateInstanceEntity gate, RunStatus expectedStatus) {
        var run = runs.findById(work.runId()).orElseThrow(() -> new ConflictException("The pending Run is missing"));
        if (run.getResourceVersion() != work.resourceVersion() || run.getStatus() != expectedStatus
                || !run.getId().equals(gate.getRunId()) || !work.nodeId().equals(gate.getNodeId())
                || !Objects.equals(work.attemptId(), gate.getNodeExecutionId()) || gate.getGateKind() != GateKind.HUMAN_INPUT
                || (gate.getStatus() != GateStatus.AWAITING_INPUT && gate.getStatus() != GateStatus.FAILED_VALIDATION)) {
            throw new ConflictException("The pending input Gate no longer matches the Run");
        }
        var attempt = attempts.findByIdAndRunId(work.attemptId(), run.getId())
                .filter(row -> row.getStatus() == NodeExecutionStatus.WAITING_GATE
                        && NodeKind.HUMAN_INPUT.equals(row.getNodeKind()))
                .orElseThrow(() -> new ConflictException("The pending input attempt no longer matches the Run"));

        var payload = readPayload(gate).filter(item -> item.path("worker_commands").isArray())
                .orElseThrow(() -> new BlockedCommand(null, "INVALID_GATE_COMMAND"));
        var accepted = acceptedEntries(payload);
        if (accepted.size() != 1) {
            throw new BlockedCommand(null, "INVALID_GATE_COMMAND");
        }
        var entry = accepted.getFirst();
        String commandId = entry.path("command_id").asText(null);
        if (!entry.path("schema_version").isIntegralNumber() || !entry.path("schema_version").canConvertToInt()
                || entry.path("schema_version").intValue() != 1) {
            throw new BlockedCommand(commandId, "UNSUPPORTED_SCHEMA_VERSION");
        }
        if (!"HUMAN_INPUT".equals(entry.path("kind").asText())) {
            throw new BlockedCommand(commandId, "UNSUPPORTED_COMMAND_KIND");
        }
        OwnedGateInputCommand command;
        try {
            command = objectMapper.treeToValue(entry, OwnedGateInputCommand.class);
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new BlockedCommand(commandId, "INVALID_GATE_COMMAND");
        }
        if (command.commandId() == null || !command.commandId().equals(command.sourceId())
                || !run.getId().equals(command.runId()) || !gate.getId().equals(command.gateId())
                || !attempt.getId().equals(command.attemptId()) || command.actorId() == null
                || command.acceptedAt() == null || command.files().isEmpty()
                || command.expectedRunVersion() + (expectedStatus == RunStatus.STOPPING ? 2 : 1)
                        != run.getResourceVersion()
                || command.expectedGateVersion() + 1 != gate.getResourceVersion()
                || command.expectedAttemptVersion() != attempt.getResourceVersion()) {
            throw new BlockedCommand(commandId, "INVALID_GATE_COMMAND");
        }
        var node = gatePolicy.requireNode(gatePolicy.parseFlowSnapshot(run), work.nodeId());
        return new PendingInput(run, gate, attempt, node, payload, entry, command);
    }

    private Optional<ObjectNode> readPayload(GateInstanceEntity gate) {
        try {
            var value = json.parse(gate.getPayloadJson(), JsonNode.class);
            return value instanceof ObjectNode payload ? Optional.of(payload) : Optional.empty();
        } catch (ValidationException invalid) {
            return Optional.empty();
        }
    }

    private List<ObjectNode> acceptedEntries(ObjectNode payload) {
        var accepted = new java.util.ArrayList<ObjectNode>();
        for (var entry : payload.path("worker_commands")) {
            if (entry instanceof ObjectNode command && "ACCEPTED".equals(command.path("status").asText())) {
                accepted.add(command);
            }
        }
        return accepted;
    }

    private void clearPending(RunEntity run, GateInstanceEntity gate) {
        if (!inputs.clearPendingGate(run.getId(), gate.getId())) {
            throw new ConflictException("The pending Gate changed");
        }
    }

    public record PendingInput(RunEntity run, GateInstanceEntity gate, NodeExecutionEntity attempt, NodeModel node,
                               ObjectNode payload, ObjectNode entry, OwnedGateInputCommand command) {}

    public record AppliedFile(String artifactKey, Path path, String sha256, long size) {}

    public record FileObservation(String workspacePath, String sha256, String status, String displayedContent) {}

    public record StoppedInput(UUID gateId, String commandId, List<FileObservation> files, String issue) {
        public StoppedInput {
            files = List.copyOf(files);
        }
    }


    public static final class BlockedCommand extends RuntimeException {
        private final String commandId;
        private final String code;

        public BlockedCommand(String commandId, String code) {
            super(code);
            this.commandId = commandId;
            this.code = code;
        }

        String commandId() {
            return commandId;
        }

        String code() {
            return code;
        }
    }
}
