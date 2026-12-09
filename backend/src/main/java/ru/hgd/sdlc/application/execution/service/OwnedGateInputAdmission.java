package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.command.OwnedGateInputCommand;
import ru.hgd.sdlc.application.execution.command.OwnedGateInputCommand.FileRef;
import ru.hgd.sdlc.application.execution.command.SubmitInputCommand;
import ru.hgd.sdlc.application.execution.command.SubmittedArtifact;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository.AcceptedFile;
import ru.hgd.sdlc.application.execution.result.AcceptedGateReply;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.GateSubmissionValidator;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RunStatusChangeLock;
import ru.hgd.sdlc.application.idempotency.IdempotencyService;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Accepts input against the stored Gate snapshot without contacting the owner or its workspace. */
@RequiredArgsConstructor
public class OwnedGateInputAdmission {
    private final OperationGateway gateway;
    private final IdempotencyService idempotency;
    private final AuthorizationService authorization;
    private final ExecutionRunRepository runs;
    private final ExecutionRunScheduleRepository schedules;
    private final ExecutionGateInstanceRepository gates;
    private final ExecutionNodeExecutionRepository executions;
    private final OwnedGateInputRepository inputs;
    private final GateDecisionPolicyService gatePolicy;
    private final GateSubmissionValidator submissionValidator;
    private final RunStateTxService runState;
    private final JsonPayloads jsonPayloads;
    private final ObjectMapper objectMapper;

    public OperationGateway.Response<AcceptedGateReply> accept(UUID gateId, SubmitInputCommand command, String key,
            User user) {
        gatePolicy.validateSubmitInputCommand(command);
        String scope = "human_input:" + gateId + ":" + user.getId();
        String hash = idempotency.hashPayload(Map.of("gate_id", gateId, "submission", command));
        var request = new OperationGateway.Request<>(requestKey(key), scope, hash, AcceptedGateReply.class);
        return gateway.acceptPreparedAndWake(request, () -> authorization.requireGateRespond(gateId, user),
                () -> command.artifacts().stream().map(this::decodeArtifact).toList(),
                () -> lockGate(gateId), (locked, artifacts) -> acceptLocked(locked, command, artifacts, user));
    }

    private LockedGate lockGate(UUID gateId) {
        UUID runId = gates.findRunIdByGateId(gateId).orElseThrow(() -> new NotFoundException("Gate not found"));
        RunEntity run = RunStatusChangeLock.lock(runs, schedules, runId);
        var gate = gates.findByIdForUpdate(gateId).filter(current -> runId.equals(current.getRunId()))
                .orElseThrow(() -> new NotFoundException("Gate not found"));
        return new LockedGate(run, gate);
    }

    private OperationGateway.Acceptance<AcceptedGateReply> acceptLocked(LockedGate locked,
            SubmitInputCommand command, List<SubmittedBytes> artifacts, User user) {
        var run = locked.run();
        var gate = locked.gate();
        gatePolicy.validateSubmitInputGateState(gate, command.expectedGateVersion());
        if (run.getStatus() != RunStatus.WAITING_GATE || run.getClearedAt() != null
                || !Objects.equals(run.getCurrentNodeId(), gate.getNodeId()) || run.getQueuedGateId() != null) {
            throw new ConflictException("The Run is no longer waiting for this input");
        }
        if (!inputs.lockAttempt(run.getId(), gate.getNodeExecutionId())) {
            throw new ConflictException("The Gate attempt no longer exists");
        }
        var attempt = executions.findByIdAndRunId(gate.getNodeExecutionId(), run.getId())
                .filter(row -> NodeKind.HUMAN_INPUT.equals(row.getNodeKind())
                        && NodeExecutionStatus.WAITING_GATE == row.getStatus()
                        && gate.getNodeId().equals(row.getNodeId()))
                .orElseThrow(() -> new ConflictException("The Gate attempt is no longer waiting for input"));
        JsonNode snapshot = jsonPayloads.parse(gate.getPayloadJson(), JsonNode.class);
        if (!(snapshot instanceof ObjectNode payload) || !payload.path("human_input_artifacts").isArray()) {
            throw new ConflictException("The Gate has no frozen input file snapshot");
        }
        var commands = commandHistory(payload);
        var commandId = UUID.randomUUID();
        var acceptedAt = Instant.now();
        var bound = bindFiles(payload.path("human_input_artifacts"), artifacts);
        var accepted = new OwnedGateInputCommand(1, commandId, "HUMAN_INPUT", "ACCEPTED", run.getId(),
                gate.getId(), attempt.getId(), run.getResourceVersion(), gate.getResourceVersion(),
                attempt.getResourceVersion(), user.getId(), acceptedAt, TextUtil.trimToNull(command.comment()),
                commandId, bound.stream().map(BoundFile::ref).toList());
        if (!inputs.stage(run.getId(), gate.getId(), commandId, bound.stream().map(BoundFile::bytes).toList())) {
            throw new ConflictException("A Gate command is already pending for the Run");
        }

        commands.add(objectMapper.valueToTree(accepted));
        gate.setPayloadJson(jsonPayloads.toJson(payload));
        gates.save(gate);
        run.setStatus(RunStatus.QUEUED);
        run.setQueuedAt(acceptedAt);
        run.setQueuedReason("gate_input_accepted");
        runState.saveGateRunState(run, gate, "gate_input_accepted", ActorType.HUMAN, user.getId().toString(),
                Map.of("command_id", commandId, "file_count", bound.size()));
        var reply = new AcceptedGateReply(gate.getId(), run.getId(), commandId,
                gate.getStatus().name().toLowerCase(Locale.ROOT), accepted.expectedGateVersion() + 1,
                "queued", TransitionName.ON_SUBMIT);
        return new OperationGateway.Acceptance<>(run.getId(), new OperationGateway.Response<>(202, reply));
    }

    private ArrayNode commandHistory(ObjectNode payload) {
        if (!payload.has("worker_commands")) {
            return payload.putArray("worker_commands");
        }
        if (!(payload.get("worker_commands") instanceof ArrayNode commands)) {
            throw new ConflictException("The Gate command history is invalid");
        }
        for (var command : commands) {
            if ("ACCEPTED".equals(command.path("status").asText())) {
                throw new ConflictException("A command is already pending for this Gate");
            }
        }
        return commands;
    }

    private List<BoundFile> bindFiles(JsonNode allowed, List<SubmittedBytes> submitted) {
        var result = new ArrayList<BoundFile>();
        var paths = new HashSet<String>();
        for (var artifact : submitted) {
            var match = matchArtifact(allowed, artifact.request());
            String workspacePath = match.path("workspace_path").asText();
            Path relative = Path.of(workspacePath);
            String targetScope = match.path("target_scope").asText("run");
            String alias = match.path("repository_alias").asText(null);
            boolean validTarget = switch (targetScope) {
                case "run" -> alias == null && relative.startsWith(".hgsdlc");
                case "project" -> alias != null && relative.startsWith(alias);
                default -> false;
            };
            if (relative.isAbsolute() || !relative.normalize().equals(relative) || !validTarget
                    || relative.getNameCount() <= 1 || !paths.add(workspacePath)) {
                throw new ConflictException("The Gate has an invalid or repeated input file path");
            }
            if (!match.has("expected_previous_sha")) {
                throw new ConflictException("The Gate input file has no frozen previous checksum");
            }
            int fileNo = result.size();
            var ref = new FileRef(fileNo, match.path("artifact_key").asText(), match.path("scope").asText(),
                    match.path("path").asText(), workspacePath, targetScope, alias,
                    match.path("expected_previous_sha").asText(null), ChecksumUtil.sha256(artifact.bytes()));
            result.add(new BoundFile(ref, new AcceptedFile(fileNo, relative.getFileName().toString(), artifact.bytes())));
        }
        return result;
    }

    private JsonNode matchArtifact(JsonNode allowed, SubmittedArtifact requested) {
        for (JsonNode artifact : allowed) {
            if (requested.artifactKey().trim().equals(artifact.path("artifact_key").asText())
                    && requested.path().trim().equals(artifact.path("path").asText())
                    && "run".equalsIgnoreCase(requested.scope().trim()) && "run".equals(artifact.path("scope").asText())) {
                return artifact;
            }
        }
        throw new ValidationException("Submitted artifact is not allowed for this human_input Gate");
    }

    private SubmittedBytes decodeArtifact(SubmittedArtifact artifact) {
        submissionValidator.validateSubmittedArtifact(artifact);
        return new SubmittedBytes(artifact, submissionValidator.decodeBase64(artifact.contentBase64()));
    }

    private String requestKey(String value) {
        try {
            if (value != null) {
                String canonical = UUID.fromString(value).toString();
                if (canonical.equalsIgnoreCase(value)) {
                    return canonical;
                }
            }
        } catch (IllegalArgumentException ignored) {
        }
        throw new ValidationException("Idempotency-Key must be a UUID");
    }

    private record LockedGate(RunEntity run, GateInstanceEntity gate) {}
    private record SubmittedBytes(SubmittedArtifact request, byte[] bytes) {}
    private record BoundFile(FileRef ref, AcceptedFile bytes) {}
}
