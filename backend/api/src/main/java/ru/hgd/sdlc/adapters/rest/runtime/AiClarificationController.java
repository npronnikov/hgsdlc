package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.execution.port.in.ExecutionClarificationUseCase;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

@RestController
@RequestMapping("/api/gates/{gateId}")
public class AiClarificationController {
    private final ExecutionClarificationUseCase clarifications;

    public AiClarificationController(ExecutionClarificationUseCase clarifications) {
        this.clarifications = clarifications;
    }

    @GetMapping("/clarification")
    public ClarificationResponse read(@PathVariable UUID gateId, @AuthenticationPrincipal User user) {
        var result = clarifications.read(gateId, user);
        var gate = result.gate();
        return new ClarificationResponse(gateId, gate.getGateKind().name().toLowerCase(Locale.ROOT),
                gate.getResourceVersion(), gate.getStatus().name().toLowerCase(Locale.ROOT),
                gate.getRunId(), gate.getNodeId(), gate.getNodeExecutionId(), gate.getClarificationTurn(),
                gate.getAssigneeRole(), result.filledForm() == null ? result.originalForm() : result.filledForm(),
                gate.getClarificationTurn(), result.originalForm(), result.filledForm(), result.summary(),
                result.canAnswer(), result.answeredBy(), result.answeredBy() == null ? null : gate.getClosedAt(),
                result.workspaceCleared(), result.continuationQueued());
    }

    @PostMapping("/answer-clarification")
    public DecisionResponse answer(@PathVariable UUID gateId, @RequestBody JsonNode body,
                                   @AuthenticationPrincipal User user) {
        JsonNode version = body.path("expected_gate_version");
        JsonNode request = body.path("request_id");
        JsonNode answers = body.path("answers");
        if (!body.isObject() || body.size() != 3 || !version.isIntegralNumber() || !version.canConvertToLong()
                || version.longValue() < 0 || !request.isTextual() || !answers.isObject()) {
            throw new ValidationException("Expected expected_gate_version, request_id and answers");
        }
        UUID requestId;
        try {
            requestId = UUID.fromString(request.textValue());
            if (!requestId.toString().equalsIgnoreCase(request.textValue())) {
                throw new IllegalArgumentException("Non-canonical UUID");
            }
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("request_id must be a UUID");
        }
        var result = clarifications.answer(gateId, version.longValue(), requestId, answers, user);
        return new DecisionResponse(result.gateId(), result.decisionId(), result.runStatus().name().toLowerCase(Locale.ROOT));
    }

    public record ClarificationResponse(
            @JsonProperty("gate_id") UUID gateId,
            @JsonProperty("gate_kind") String gateKind,
            @JsonProperty("gate_version") long gateVersion,
            String status,
            @JsonProperty("run_id") UUID runId,
            @JsonProperty("node_id") String nodeId,
            @JsonProperty("node_execution_id") UUID nodeExecutionId,
            @JsonProperty("turn_no") int turnNo,
            @JsonProperty("assignee_role") String assigneeRole,
            JsonNode form,
            @JsonProperty("form_version") int formVersion,
            @JsonProperty("original_form") JsonNode originalForm,
            @JsonProperty("filled_form") JsonNode filledForm,
            JsonNode summary,
            @JsonProperty("can_answer") boolean canAnswer,
            @JsonProperty("answered_by") String answeredBy,
            @JsonProperty("answered_at") Instant answeredAt,
            @JsonProperty("workspace_cleared") boolean workspaceCleared,
            @JsonProperty("continuation_queued") boolean continuationQueued
    ) {}

    public record DecisionResponse(
            @JsonProperty("gate_id") UUID gateId,
            @JsonProperty("decision_id") UUID decisionId,
            @JsonProperty("run_status") String runStatus
    ) {}
}
