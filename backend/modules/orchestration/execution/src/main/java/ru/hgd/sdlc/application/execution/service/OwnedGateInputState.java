package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.OwnedGateInputCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopFinalizer.FileObservation;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OwnedGateInputState {
    private final ExecutionRunRepository runs;
    private final ExecutionGateInstanceRepository gates;
    private final ExecutionNodeExecutionRepository attempts;
    private final OwnedGateInputRepository inputs;
    private final GateDecisionPolicyService gatePolicy;
    private final ObjectMapper objectMapper;
    private final JsonPayloads json;

    @Transactional(readOnly = true)
    public PendingInput readForStop(RunWork work, UUID gateId) {
        var gate = gates.findById(gateId).orElseThrow(() -> new ConflictException("The pending Gate is missing"));
        return loadPending(work, gate, RunStatus.STOPPING);
    }

    PendingInput loadPending(RunWork work, GateInstanceEntity gate, RunStatus expectedStatus) {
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

    Optional<ObjectNode> readPayload(GateInstanceEntity gate) {
        try {
            var value = json.parse(gate.getPayloadJson(), JsonNode.class);
            return value instanceof ObjectNode payload ? Optional.of(payload) : Optional.empty();
        } catch (ValidationException invalid) {
            return Optional.empty();
        }
    }

    List<ObjectNode> acceptedEntries(ObjectNode payload) {
        var accepted = new java.util.ArrayList<ObjectNode>();
        for (var entry : payload.path("worker_commands")) {
            if (entry instanceof ObjectNode command && "ACCEPTED".equals(command.path("status").asText())) {
                accepted.add(command);
            }
        }
        return accepted;
    }

    void clearPending(RunEntity run, GateInstanceEntity gate) {
        if (!inputs.clearPendingGate(run.getId(), gate.getId())) {
            throw new ConflictException("The pending Gate changed");
        }
    }

    public record PendingInput(RunEntity run, GateInstanceEntity gate, NodeExecutionEntity attempt, NodeModel node,
                               ObjectNode payload, ObjectNode entry, OwnedGateInputCommand command) {}

    JsonNode fileOutcomes(List<FileObservation> observations) {
        return objectMapper.valueToTree(observations.stream()
                .map(item -> json.mapOf("workspace_path", item.workspacePath(), "sha256", item.sha256(),
                        "status", item.status())).toList());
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
