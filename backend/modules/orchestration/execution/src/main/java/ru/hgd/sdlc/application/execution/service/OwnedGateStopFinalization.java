package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopFinalizer.StoppedInput;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Instant;

@Service
@RequiredArgsConstructor
public class OwnedGateStopFinalization {
    static final String RESTORED_REPOSITORIES = "restored_repositories";

    private final ExecutionGateInstanceRepository gates;
    private final OwnedGateInputState inputState;
    private final AuditTxService audit;
    private final JsonPayloads json;

    @Transactional(propagation = Propagation.MANDATORY)
    public void finishStoppedCommand(RunEntity run, StoppedInput observation) {
        var gate = gates.findByIdForUpdate(observation.gateId())
                .filter(row -> run.getId().equals(row.getRunId())
                        && (row.getGateKind() == GateKind.HUMAN_INPUT || row.getGateKind() == GateKind.HUMAN_APPROVAL))
                .orElseThrow(() -> new ConflictException("The pending Gate no longer matches the Run"));
        boolean input = gate.getGateKind() == GateKind.HUMAN_INPUT;
        String auditType = input ? "gate_input_cancelled" : "gate_approval_cancelled";
        var auditDetails = input
                ? json.mapOf("command_id", observation.commandId(), "file_outcomes_issue", observation.issue())
                : json.mapOf("repository_outcomes_issue", "GATE_APPROVAL_OUTCOMES_UNAVAILABLE");
        var snapshot = inputState.readPayload(gate);
        if (snapshot.isPresent()) {
            var payload = snapshot.get();
            for (var entry : inputState.acceptedEntries(payload)) {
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
                        entry.set("file_outcomes", inputState.fileOutcomes(observation.files()));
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
        inputState.clearPending(run, gate);
        audit.appendAuditInCurrentTransaction(run.getId(), gate.getNodeExecutionId(), gate.getId(), auditType,
                ActorType.SYSTEM, "runtime", auditDetails);
    }

    private boolean isRework(ObjectNode entry) {
        String kind = entry.path("kind").asText();
        return "REWORK".equals(kind) || ("REVIEW_OUTCOME".equals(kind) && "REWORK".equals(entry.path("verdict").asText()));
    }

    private ObjectNode stoppedReworkRepositories(ObjectNode payload, ObjectNode entry) {
        var outcomes = payload.objectNode();
        var intent = payload.path(HumanApprovalContract.FINALIZATION_INTENT_KEY);
        boolean armed = "worker_rework".equals(intent.path("kind").asText())
                && entry.path("command_id").equals(intent.path("command_id"));
        boolean keepChanges = entry.path("effective_request").path("keepChanges").asBoolean();
        var restored = intent.path(RESTORED_REPOSITORIES);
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

}
