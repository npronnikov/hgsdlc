package ru.hgd.sdlc.application.authz;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCycleRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewSlotRepository;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.GateView;
import ru.hgd.sdlc.application.execution.support.AiClarificationPolicy;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.application.execution.support.RunFlowSnapshot;
import ru.hgd.sdlc.domain.auth.RoleAssignments;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateReviewSlotStatus;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.domain.shared.ValidationException;

@RequiredArgsConstructor
public class GateVisibility {
    private final ObjectMapper mapper;
    private final GateReviewCycleRepository cycles;
    private final GateReviewSlotRepository slots;

    public GateView forProductOwner(GateView gate, RunView run, User actor) {
        var access = access(gate, run, actor);
        return new GateView(gate.id(), gate.runId(), gate.nodeExecutionId(), gate.nodeId(), gate.gateKind(),
                gate.status(), gate.assigneeRole(), access.allowed() ? gate.payloadJson() : null,
                access.allowed() ? gate.clarificationTurn() : null, gate.openedAt(), gate.closedAt(),
                gate.resourceVersion(), access.allowed(), access.roles());
    }

    private Access access(GateView gate, RunView run, User actor) {
        try {
            var node = RunFlowSnapshot.requireNode(RunFlowSnapshot.parse(mapper, run.flowSnapshotJson()), gate.nodeId());
            if (gate.status() == GateStatus.REVIEW_IN_PROGRESS) {
                var pending = cycles.findByGateId(gate.id()).stream()
                        .flatMap(cycle -> slots.findByCycleId(cycle.getId()).stream())
                        .filter(slot -> slot.getStatus() == GateReviewSlotStatus.PENDING
                                || slot.getStatus() == GateReviewSlotStatus.IN_PROGRESS)
                        .toList();
                boolean eligible = HumanApprovalContract.assigneeRoles(node).stream().anyMatch(actor::hasTeamRole)
                        || pending.stream().anyMatch(slot -> slot.getReviewerUserId() == null
                            ? actor.hasTeamRole(slot.getReviewerRole())
                            : Objects.equals(actor.getId(), slot.getReviewerUserId()));
                return new Access(eligible, pending.stream().map(slot -> slot.getReviewerRole().name()).toList());
            }
            var roles = switch (gate.gateKind()) {
                case HUMAN_APPROVAL -> HumanApprovalContract.assigneeRoles(node).stream().map(Enum::name).toList();
                case HUMAN_INPUT -> GateDecisionPolicyService.resolveAllowedRoles(node).stream()
                        .map(RoleAssignments::normalizeName).toList();
                case AI_CLARIFICATION -> {
                    TeamRole assignee = AiClarificationPolicy.assignee(node);
                    yield assignee == null ? RoleAssignments.DEFAULT_INPUT_ROLES : List.of(assignee.name());
                }
            };
            return new Access(actor.hasAnyRoleName(roles), roles);
        } catch (ValidationException | IllegalArgumentException ex) {
            return new Access(false, List.of());
        }
    }

    private record Access(boolean allowed, List<String> roles) {}
}
