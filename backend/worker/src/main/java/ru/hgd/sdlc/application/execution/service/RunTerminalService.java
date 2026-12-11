package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService.AttemptPlan;
import ru.hgd.sdlc.application.execution.PublishPipelineTxService;
import ru.hgd.sdlc.application.execution.RunNodeTransitionTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.domain.catalog.workflow.TransitionName;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class RunTerminalService {
    // on_timeout внешнего гейта ведёт в терминал «не успели» — это провальный
    // исход рана, а не успех: без него resolveTerminalStatus посчитает COMPLETED
    private static final Set<String> FAILURE_TRANSITIONS = Set.of(
            TransitionName.ON_FAILURE,
            TransitionName.IMPLICIT_FAILURE,
            TransitionName.ON_TIMEOUT
    );

    private final NodeExecutionTxService nodeExecutionTxService;
    private final RunNodeTransitionTxService nodeTransitions;
    private final PublishPipelineTxService publishPipelineTxService;
    private final ExecutionAuditEventRepository auditEventRepository;
    private final ObjectMapper objectMapper;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean completeOwnedTerminalNode(RunWork work, AttemptPlan plan) {
        if (!nodeExecutionTxService.recordOwnedTerminalStart(work, plan)) {
            return false;
        }
        if (resolveTerminalStatus(work.runId()) == RunStatus.FAILED) {
            nodeTransitions.completeOwnedTerminalFailure(work, plan.attemptId());
        } else {
            publishPipelineTxService.queueOwnedTerminalPublish(work, plan.attemptId());
        }
        return true;
    }

    public RunStatus resolveTerminalStatus(UUID runId) {
        if (auditEventRepository.existsByRunIdAndEventType(runId, "run_give_up_requested")) {
            return RunStatus.FAILED;
        }
        return auditEventRepository.findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(runId, "transition_applied")
                .map(event -> {
                    try {
                        Map<String, Object> payload = objectMapper.readValue(event.getPayloadJson(),
                                new TypeReference<>() {
                                });
                        String transition = String.valueOf(payload.getOrDefault("transition", ""));
                        return FAILURE_TRANSITIONS.contains(transition) ? RunStatus.FAILED : RunStatus.COMPLETED;
                    } catch (Exception ex) {
                        return RunStatus.COMPLETED;
                    }
                })
                .orElse(RunStatus.COMPLETED);
    }
}
