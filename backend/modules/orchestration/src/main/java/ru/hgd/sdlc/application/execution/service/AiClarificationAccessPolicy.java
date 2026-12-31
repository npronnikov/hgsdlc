package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.support.BenchmarkGateContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.authz.port.in.RunAccess;
import ru.hgd.sdlc.application.benchmark.BenchmarkGatePolicy;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.support.AiClarificationPolicy;
import ru.hgd.sdlc.application.execution.support.RunFlowSnapshot;
import ru.hgd.sdlc.domain.auth.RoleAssignments;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.List;
import java.util.Objects;

@Component
@RequiredArgsConstructor
public class AiClarificationAccessPolicy {
    private static final List<GateStatus> AWAITING_INPUT = List.of(GateStatus.AWAITING_INPUT);

    private final RunAccess authorization;
    private final BenchmarkGatePolicy benchmark;
    private final ExecutionGateInstanceRepository gates;
    private final ExecutionNodeExecutionRepository executions;
    private final ObjectMapper mapper;

    public boolean isInboxTask(GateInstanceEntity gate, User user) {
        try {
            return canAnswer(authorization.requireRunView(gate.getRunId(), user), gate, user);
        } catch (NotFoundException | ForbiddenException ex) {
            return false;
        }
    }

    boolean canAnswer(RunEntity run, GateInstanceEntity gate, User user) {
        NodeExecutionEntity execution = executionFor(gate);
        return isCurrentQuestion(run, gate) && matchesExecution(run, execution, NodeExecutionStatus.WAITING_GATE)
                && hasAnswerAccess(run, gate, user);
    }

    void requireAnswerAccess(RunEntity run, GateInstanceEntity gate, User user) {
        if (!hasAnswerAccess(run, gate, user)) {
            throw new ForbiddenException("Actor cannot answer this clarification");
        }
    }

    // Eligibility is independent of the current attempt: a successful answer advances the Run before a replay.
    private boolean hasAnswerAccess(RunEntity run, GateInstanceEntity gate, User user) {
        if (!benchmark.isClarificationAllowed(BenchmarkGateContext.fromRun(run), gate.getId(), user)) {
            return false;
        }
        var node = RunFlowSnapshot.requireNode(RunFlowSnapshot.parse(mapper, run), gate.getNodeId());
        TeamRole assignee = AiClarificationPolicy.assignee(node);
        return AiClarificationPolicy.isAvailable(run, node) && (authorization.isPlatformOperator(user)
                || (assignee == null ? RoleAssignments.TEAM_MEMBER_ROLES.stream().anyMatch(user::hasTeamRole)
                                     : user.hasTeamRole(assignee)));
    }

    boolean isCurrentQuestion(RunEntity run, GateInstanceEntity gate) {
        return run.getStatus() == RunStatus.WAITING_GATE && run.getClearedAt() == null
                && gate.getStatus() == GateStatus.AWAITING_INPUT && gate.getClosedAt() == null
                && gates.findFirstByRunIdAndStatusInOrderByOpenedAtDesc(run.getId(), AWAITING_INPUT)
                        .filter(active -> active.getId().equals(gate.getId())).isPresent();
    }

    boolean matchesExecution(RunEntity run, NodeExecutionEntity execution, NodeExecutionStatus status) {
        return execution != null && run.getId().equals(execution.getRunId())
                && Objects.equals(run.getCurrentNodeId(), execution.getNodeId())
                && NodeKind.AI.equals(execution.getNodeKind()) && execution.getStatus() == status
                && execution.getAgentSessionId() != null
                && executions.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), execution.getNodeId())
                        .filter(latest -> latest.getId().equals(execution.getId())).isPresent();
    }

    NodeExecutionEntity executionFor(GateInstanceEntity gate) {
        return executions.findByIdAndRunId(gate.getNodeExecutionId(), gate.getRunId()).orElse(null);
    }
}
