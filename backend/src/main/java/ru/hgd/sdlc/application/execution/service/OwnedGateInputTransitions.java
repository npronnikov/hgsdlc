package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.OwnedGateInputCommand;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputState.BlockedCommand;
import ru.hgd.sdlc.application.execution.service.OwnedGateInputState.PendingInput;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopFinalizer.FileObservation;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopFinalizer.StoppedInput;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.GateStepSummaryBuilder;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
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
    private final ExecutionGateInstanceRepository gates;
    private final ExecutionAuditEventRepository audits;
    private final OwnedGateInputRepository inputs;
    private final OwnedGateInputState inputState;
    private final OwnedGateStopFinalization stopFinalization;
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
        return Optional.of(inputState.loadPending(work, gate, RunStatus.QUEUED));
    }

    public void finishStoppedCommand(RunEntity run, StoppedInput observation) {
        stopFinalization.finishStoppedCommand(run, observation);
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
        inputState.clearPending(run, gate);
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
        current.entry().set("file_outcomes", inputState.fileOutcomes(observations));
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
        inputState.clearPending(run, gate);
        run.setStatus(RunStatus.WAITING_GATE);
        run.setQueuedAt(null);
        run.setQueuedReason(null);
        state.saveGateRunState(run, gate, "gate_input_unapplied", ActorType.SYSTEM, "runtime",
                Map.of("command_id", expected.commandId(), "outcome", outcome));
        return true;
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
        var pending = inputState.loadPending(work, gate, RunStatus.QUEUED);
        if (!pending.command().equals(expected)) {
            return Optional.empty();
        }
        return Optional.of(pending);
    }

    public record AppliedFile(String artifactKey, Path path, String sha256, long size) {}
}
