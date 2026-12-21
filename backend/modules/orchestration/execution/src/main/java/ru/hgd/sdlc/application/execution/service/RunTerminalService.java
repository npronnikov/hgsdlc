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
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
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
        TerminalOutcome terminal = resolveTerminal(work.runId());
        if (terminal.status() == RunStatus.FAILED) {
            nodeTransitions.completeOwnedTerminalFailure(work, plan.attemptId(), terminal.errorCode(),
                    terminal.errorMessage());
        } else {
            publishPipelineTxService.queueOwnedTerminalPublish(work, plan.attemptId());
        }
        return true;
    }

    public RunStatus resolveTerminalStatus(UUID runId) {
        return resolveTerminal(runId).status();
    }

    record TerminalOutcome(RunStatus status, String errorCode, String errorMessage) {
        static final TerminalOutcome COMPLETED = new TerminalOutcome(RunStatus.COMPLETED, null, null);
    }

    /**
     * Маршрут {@code on_timeout} ведёт в терминал после таймаута внешнего гейта, не оставляя
     * запуску своего кода ошибки: причина отказа берётся из события таймаута.
     */
    TerminalOutcome resolveTerminal(UUID runId) {
        if (auditEventRepository.existsByRunIdAndEventType(runId, "run_give_up_requested")) {
            return new TerminalOutcome(RunStatus.FAILED, null, null);
        }
        return auditEventRepository.findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(runId, "transition_applied")
                .map(event -> {
                    Map<String, Object> payload = payload(event);
                    String transition = String.valueOf(payload.getOrDefault("transition", ""));
                    if (!FAILURE_TRANSITIONS.contains(transition)) {
                        return TerminalOutcome.COMPLETED;
                    }
                    Map<String, Object> reason = TransitionName.ON_TIMEOUT.equals(transition)
                            ? gateTimeoutReason(runId) : Map.of();
                    return new TerminalOutcome(RunStatus.FAILED, text(reason.get("error_code")),
                            text(reason.get("error_message")));
                })
                .orElse(TerminalOutcome.COMPLETED);
    }

    private Map<String, Object> gateTimeoutReason(UUID runId) {
        return auditEventRepository.findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(runId, "external_gate_timed_out")
                .map(this::payload).orElse(Map.of());
    }

    private Map<String, Object> payload(AuditEventEntity event) {
        try {
            return objectMapper.readValue(event.getPayloadJson(), new TypeReference<>() {
            });
        } catch (Exception ex) {
            return Map.of();
        }
    }

    private static String text(Object value) {
        return value instanceof String string ? string : null;
    }
}
