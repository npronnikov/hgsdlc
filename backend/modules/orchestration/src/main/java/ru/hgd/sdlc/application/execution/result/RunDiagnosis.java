package ru.hgd.sdlc.application.execution.result;

import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.shared.content.SafeOutputJson;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.AuditView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.NodeView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.execution.service.RunContinuationPolicy;
import ru.hgd.sdlc.domain.execution.AuditEvent;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.util.SecretText;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiFunction;

/** Do not mix an earlier failure into diagnostics for a later attempt or a publish failure. */
public record RunDiagnosis(UUID execution, String code, String message, String event,
                           String evidence, boolean retryable, boolean recoverable,
                           boolean republishable) {
    private static final ObjectMapper JSON = new ObjectMapper();

    public static RunDiagnosis resolve(RunView run, List<NodeView> nodes,
                                       BiFunction<UUID, String, AuditView> latest,
                                       List<String> retryCodes, boolean canOperate) {
        if (run.status() != RunStatus.CRASHED && !RunStatus.failedStatuses().contains(run.status())) {
            return new RunDiagnosis(null, null, null, null, null, false, false, false);
        }
        var transition = run.status() == RunStatus.FAILED ? latest.apply(null, "transition_applied") : null;
        if (RunContinuationPolicy.targetsCurrent(run, transition, "on_timeout")) {
            var id = transition.nodeExecutionId();
            var timeout = latest.apply(id, "external_gate_timed_out");
            if (timeout != null && Objects.equals(timeout.runId(), run.id()) && id.equals(timeout.nodeExecutionId())
                    && "external_gate_timed_out".equals(timeout.eventType()) && timeout.sequenceNo() > transition.sequenceNo()
                    && nodes.stream().anyMatch(n -> id.equals(n.id()) && Objects.equals(n.runId(), run.id())
                        && !Boolean.FALSE.equals(n.currentLine()) && "external_gate".equals(n.nodeKind())
                        && n.status() == ru.hgd.sdlc.domain.execution.NodeExecutionStatus.SUCCEEDED)) {
                return new RunDiagnosis(id, SecretText.redactOutput(run.errorCode()), SecretText.redactOutput(run.errorMessage()),
                        timeout.eventType(), excerpt(timeout), false, false, false);
            }
        }
        var attempt = RunContinuationPolicy.failureSource(run, nodes, transition);
        var node = attempt != null && run.errorCode() != null && !run.errorCode().equals(attempt.errorCode())
                ? null : attempt;
        var event = matchingEvent(run, node, latest);
        var message = node != null && node.errorMessage() != null ? node.errorMessage() : run.errorMessage();
        boolean retry = canOperate && RunContinuationPolicy.retryRejection(run, retryCodes) == null
                && RunContinuationPolicy.retryCheckpointAvailable(run, node);
        return new RunDiagnosis(node == null ? null : node.id(), SecretText.redactOutput(run.errorCode()),
                SecretText.redactOutput(message), event == null ? null : event.eventType(), excerpt(event), retry,
                canOperate && RunContinuationPolicy.canRecover(run, attempt),
                canOperate && RunContinuationPolicy.canRetryPublication(run));
    }

    private static AuditView matchingEvent(RunView run, NodeView node, BiFunction<UUID, String, AuditView> latest) {
        UUID id = node == null ? null : node.id();
        List<String> types = switch (run.status()) {
            case CRASHED -> List.of(AuditEvent.RUN_CRASHED);
            case PUBLISH_FAILED -> "PR_CLOSED_WITHOUT_MERGE".equals(run.errorCode())
                    ? List.of("publish_failed", "publish_pr_group_rejected") : List.of("publish_failed");
            case FAILED -> id == null ? List.of(AuditEvent.RUN_FAILED)
                    : "NODE_VALIDATION_FAILED".equals(run.errorCode())
                        ? List.of(AuditEvent.NODE_VALIDATION_FAILED, AuditEvent.NODE_EXECUTION_FAILED, AuditEvent.RUN_FAILED)
                        : List.of(AuditEvent.NODE_EXECUTION_FAILED, AuditEvent.NODE_VALIDATION_FAILED, AuditEvent.RUN_FAILED);
            default -> List.of();
        };
        for (String type : types) {
            var event = latest.apply(id, type);
            // A null node filter in the audit query matches every attempt. Only accept run-level
            // events for run-level failures, and never reuse a previous interruption.
            if (event == null || !type.equals(event.eventType()) || !Objects.equals(event.runId(), run.id())
                    || !Objects.equals(event.nodeExecutionId(), id)) continue;
            var since = node == null ? run.finishedAt() : node.startedAt();
            if (since != null && (event.eventTime() == null || event.eventTime().isBefore(since))) continue;
            if (matchesPayload(run, id, event)) return event;
        }
        return null;
    }

    private static boolean matchesPayload(RunView run, UUID id, AuditView event) {
        if (event.payloadJson() == null) return true;
        try {
            var payload = JSON.readTree(event.payloadJson());
            return (!payload.hasNonNull("error_code") || Objects.equals(run.errorCode(), payload.path("error_code").asText()))
                    && (!payload.hasNonNull("current_node_id")
                        || Objects.equals(run.currentNodeId(), payload.path("current_node_id").asText()))
                    && (!payload.hasNonNull("crashed_node_execution_id")
                        || (id != null && id.toString().equals(payload.path("crashed_node_execution_id").asText())))
                    && (run.status() != RunStatus.PUBLISH_FAILED || !payload.hasNonNull("step")
                        || Objects.equals(run.publishErrorStep(), payload.path("step").asText()));
        } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
            return false;
        }
    }

    // Redact only the public response. Internal execution consumers need the original summary.
    public static String safeSummary(String summary) {
        return SafeOutputJson.summary(summary);
    }

    private static String excerpt(AuditView event) {
        if (event == null || event.payloadJson() == null) return null;
        try {
            var payload = JSON.readTree(event.payloadJson());
            for (var key : List.of("reason", "stderr", "stdout", "error_message", "message", "exit_code", "deadline_at")) {
                var value = payload.path(key).asText("");
                if (!value.isBlank()) return SecretText.redactOutput(key + " = " + value);
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
            // Unstructured audit payloads may contain private launch data.
        }
        return null;
    }
}
