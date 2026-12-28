package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Invalidates pending visual confirmations in a short transaction before the owner writes HTML. */
@RequiredArgsConstructor
public class VisualGateProofInvalidation {
    private final ExecutionRunRepository runs;
    private final ExecutionGateInstanceRepository gates;
    private final HumanApprovalContract approvalContract;
    private final JsonPayloads json;

    /** Fence pending visual selections before a sanctioned workspace write changes their source. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void invalidateVisualCommentProofs(UUID runId, UUID gateId, String workspacePath) {
        var run = runs.findByIdForUpdate(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
        if (run.getStatus().isStoppingOrCancelled()) {
            throw new ConflictException("Gate changes are unavailable after Stop");
        }
        var gate = gates.findByIdForUpdate(gateId).filter(current -> runId.equals(current.getRunId()))
                .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        if (gate.getGateKind() != GateKind.HUMAN_APPROVAL || !List.of(GateStatus.AWAITING_ASSIGNEE_DECISION,
                GateStatus.REVIEW_IN_PROGRESS, GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION, GateStatus.TAKEOVER_IN_PROGRESS)
                .contains(gate.getStatus())) return;
        if (gate.getStatus() != GateStatus.TAKEOVER_IN_PROGRESS) approvalContract.requireNoFinalizationIntent(gate);
        if (gate.getPayloadJson() == null || gate.getPayloadJson().isBlank()) return;
        var payload = json.parse(gate.getPayloadJson(), JsonNode.class);
        if (!(payload instanceof ObjectNode object)) return;
        if (!(object.get(GateReviewCommentContextSnapshot.PAYLOAD_KEY)
                instanceof ObjectNode contexts)) return;
        List<String> invalidated = new ArrayList<>();
        contexts.fields().forEachRemaining(entry -> {
            var proof = entry.getValue();
            if (!proof.path("visualContext").isObject()) return;
            var binding = proof.path("binding");
            String path = binding.path("artifact").path("workspacePath").asText(null);
            if (path == null && "HEAD".equals(binding.path("side").asText())) {
                path = binding.path("repositoryAlias").asText() + "/" + binding.path("filePath").asText();
            }
            if (workspacePath.equals(path)) invalidated.add(entry.getKey());
        });
        if (!invalidated.isEmpty()) {
            contexts.remove(invalidated);
            gate.setPayloadJson(json.toJson(object));
            gates.save(gate);
        }
    }

}
