package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.command.ApproveGateCommand;
import ru.hgd.sdlc.application.execution.command.ReworkGateCommand;
import ru.hgd.sdlc.application.execution.result.*;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.GateReviewVerdict;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class GateReviewRestMapper {
    private static final TypeReference<Map<String, Object>> RESPONSE_MAP = new TypeReference<>() {};
    private final ObjectMapper mapper;
    private final ObjectMapper responses;

    public GateReviewRestMapper(ObjectMapper mapper) {
        this.mapper = mapper;
        // Naming applies only to public responses; stored command receipts retain their existing format.
        this.responses = mapper.copy().setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
    }

    public Map<String, Object> state(GateReviewStateViewResult view) {
        return responses.convertValue(project(view), RESPONSE_MAP);
    }

    public Map<String, Object> review(GateReviewReadResult result) {
        return responses.convertValue(new ReviewResponse(project(result.state()), result.gate(),
                result.finalDecision(), result.permissions(), result.commentSummary(), result.roleCandidates(),
                result.assigneeRoles(), result.reworkResumeAvailable()), RESPONSE_MAP);
    }

    public Map<String, Object> comment(GateReviewCommentResult comment) {
        var range = comment.startLine() == null ? null : new Range(comment.startLine(), comment.startColumn(),
                comment.endLine(), comment.endColumn());
        return responses.convertValue(new CommentResponse(comment,
                comment.visualContext() != null ? "VISUAL" : comment.artifactContext() != null ? "RUN_ARTIFACT" : range == null ? "GENERAL" : "CODE", range), RESPONSE_MAP);
    }

    public Map<String, Object> reply(GateReviewReplyResult reply) {
        return responses.convertValue(reply, RESPONSE_MAP);
    }

    private StateResponse project(GateReviewStateViewResult view) {
        var state = view.state();
        var cycle = state.cycle();
        Object payload = cycle == null ? null : payload(cycle.initialDecisionPayloadJson(), cycle.initialVerdict());
        return new StateResponse(state.gateId(), state.runId(), state.phase(), state.gateVersion(), state.assigneeRole(),
                cycle == null ? null : cycle.initialVerdict(), payload,
                cycle == null ? null : new CycleResponse(cycle, payload, view.initiatedByDisplayName()),
                state.slots().stream().map(slot -> new SlotResponse(slot, view.reviewerDisplayNames().get(slot.id()))).toList());
    }

    private Object payload(String json, GateReviewVerdict verdict) {
        try {
            if (verdict == GateReviewVerdict.APPROVE) return mapper.readValue(json, ApproveGateCommand.class);
            var rework = mapper.readTree(json);
            if (rework instanceof com.fasterxml.jackson.databind.node.ObjectNode payload) {
                payload.remove("frozenDiscussion");
            }
            return mapper.treeToValue(rework, ReworkGateCommand.class);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Invalid saved initial decision");
        }
    }

    private record StateResponse(UUID gateId, UUID runId, GateStatus phase, long gateVersion, TeamRole assigneeRole,
            GateReviewVerdict initialVerdict, Object initialDecisionPayload, CycleResponse cycle, List<SlotResponse> slots) {}

    private record ReviewResponse(@JsonUnwrapped StateResponse state, GateReviewReadResult.Gate gate,
            GateReviewReadResult.FinalDecision finalDecision, GateReviewReadResult.Permissions permissions,
            GateReviewReadResult.CommentSummary commentSummary, List<GateReviewReadResult.RoleCandidate> roleCandidates,
            List<TeamRole> assigneeRoles, boolean reworkResumeAvailable) {}

    private record CycleResponse(
            @JsonUnwrapped @JsonIgnoreProperties("initial_decision_payload_json") GateReviewStateResult.Cycle cycle,
            Object initialDecisionPayload, String initiatedByDisplayName) {}

    private record SlotResponse(@JsonUnwrapped GateReviewStateResult.Slot slot, String reviewerDisplayName) {}

    private record CommentResponse(
            @JsonUnwrapped @JsonIgnoreProperties({"start_line", "start_column", "end_line", "end_column"}) GateReviewCommentResult comment,
            String contextType, Range range) {}

    private record Range(Integer startLine, Integer startColumn, Integer endLine, Integer endColumn) {}
}
