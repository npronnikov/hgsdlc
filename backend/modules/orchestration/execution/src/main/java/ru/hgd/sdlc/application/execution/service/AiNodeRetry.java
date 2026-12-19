package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.JsonNode;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.support.RunFlowSnapshot;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

final class AiNodeRetry {
    private static final String CAPACITY_REQUEUE_REASON = "capacity_requeue";

    private AiNodeRetry() {}

    static boolean isRetryable(RetryPolicy policy, String errorCode) {
        String normalized = TextUtil.normalize(TextUtil.trimToNull(errorCode));
        return policy != null && !normalized.startsWith("acp_completion_") && policy.onErrors().contains(normalized);
    }

    static int countConsecutiveRetryableFailures(List<NodeExecutionEntity> executions, Set<String> retryableErrors,
            UUID unfinishedAttemptId) {
        int consecutiveFailures = 0;
        for (NodeExecutionEntity candidate : executions) {
            if ((unfinishedAttemptId != null && unfinishedAttemptId.equals(candidate.getId()))
                    || isCapacityRequeueCancellation(candidate)) {
                continue;
            }
            if (candidate.getStatus() != NodeExecutionStatus.FAILED) {
                break;
            }
            String normalizedErrorCode = TextUtil.normalize(TextUtil.trimToNull(candidate.getErrorCode()));
            if (normalizedErrorCode.isBlank() || !retryableErrors.contains(normalizedErrorCode)) {
                break;
            }
            consecutiveFailures++;
        }
        return consecutiveFailures;
    }

    private static boolean isCapacityRequeueCancellation(NodeExecutionEntity execution) {
        return execution != null
                && execution.getStatus() == NodeExecutionStatus.CANCELLED
                && CAPACITY_REQUEUE_REASON.equals(TextUtil.normalize(TextUtil.trimToNull(execution.getErrorCode())));
    }

    static RetryPolicy resolveAiRetryPolicy(NodeModel node) {
        if (node == null || !NodeKind.AI.equals(RunFlowSnapshot.normalizeNodeKind(node))
                || node.getRetryPolicy() == null || !node.getRetryPolicy().isObject()) {
            return null;
        }
        JsonNode retryPolicy = node.getRetryPolicy();
        JsonNode attemptsNode = retryPolicy.get("attempts");
        JsonNode onErrorsNode = retryPolicy.get("on_errors");
        if (attemptsNode == null || !attemptsNode.canConvertToInt()) {
            return null;
        }
        int attempts = attemptsNode.asInt();
        if (attempts < 1 || onErrorsNode == null || !onErrorsNode.isArray() || onErrorsNode.isEmpty()) {
            return null;
        }
        Set<String> onErrors = new LinkedHashSet<>();
        for (JsonNode onErrorNode : onErrorsNode) {
            String normalizedErrorCode = TextUtil.normalize(TextUtil.trimToNull(onErrorNode.asText(null)));
            if (!normalizedErrorCode.isBlank()) {
                onErrors.add(normalizedErrorCode);
            }
        }
        if (onErrors.isEmpty()) {
            return null;
        }
        return new RetryPolicy(attempts, onErrors);
    }

    record RetryPolicy(
            int attempts,
            Set<String> onErrors) {
    }
}
