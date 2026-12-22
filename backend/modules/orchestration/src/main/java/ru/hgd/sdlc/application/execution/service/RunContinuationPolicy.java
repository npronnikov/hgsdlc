package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.NodeView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.AuditView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunCheckpoint;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunStartFailure;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Pure metadata checks shared by the console and the owner. Git, adapters and ownership are
 * checked again by the worker under its normal execution fence. */
public final class RunContinuationPolicy {
    private static final ObjectMapper JSON = new ObjectMapper();
    private RunContinuationPolicy() {}

    private static boolean startFailure(RunView run) {
        return RunStartFailure.isNonRecoverable(run.errorCode())
                || "WORKSPACE_PREPARATION_FAILED".equals(run.errorCode());
    }

    private static final Comparator<NodeView> ATTEMPT_ORDER = Comparator.comparingInt(NodeView::attemptNo)
            .thenComparing(NodeView::startedAt, Comparator.nullsFirst(Comparator.naturalOrder()));

    public static NodeView failureSource(RunView run, List<NodeView> nodes, AuditView transition) {
        if (startFailure(run) || run.currentNodeId() == null) return null;
        if (run.status() == RunStatus.CRASHED) {
            // The owner fence selects the newest attempt first, then checks its state. Filtering
            // out superseded attempts before choosing one could revive an older interruption.
            return nodes.stream()
                    .filter(n -> Objects.equals(run.id(), n.runId()) && run.currentNodeId().equals(n.nodeId()))
                    .max(ATTEMPT_ORDER)
                    .filter(n -> n.id() != null && isInterrupted(n.status(), n.currentLine())).orElse(null);
        }
        if (run.status() != RunStatus.FAILED) return null;
        var active = nodes.stream()
                .filter(n -> Objects.equals(run.id(), n.runId()))
                .filter(n -> Boolean.TRUE.equals(n.currentLine())
                        || (!run.perAttemptCheckpoints() && n.currentLine() == null))
                .toList();
        var current = active.stream().filter(n -> run.currentNodeId().equals(n.nodeId()))
                .max(ATTEMPT_ORDER).orElse(null);
        boolean terminal = current == null ? terminalInSnapshot(run) : NodeKind.TERMINAL.equalsIgnoreCase(current.nodeKind());
        // Attempt numbers are local to a node. Use the actual edge into the terminal.
        // On legacy runs without an edge, accept only one latest matching failure.
        var candidate = current;
        if (terminal) {
            var latest = active.stream().filter(n -> !NodeKind.TERMINAL.equalsIgnoreCase(n.nodeKind()))
                    .collect(java.util.stream.Collectors.toMap(NodeView::nodeId, n -> n,
                            java.util.function.BinaryOperator.maxBy(ATTEMPT_ORDER))).values();
            if (transition != null) {
                if (!targetsCurrent(run, transition, null)) return null;
                candidate = latest.stream().filter(n -> Objects.equals(n.id(), transition.nodeExecutionId()))
                        .findFirst().orElse(null);
            } else {
                var lastStart = latest.stream().map(NodeView::startedAt).filter(Objects::nonNull)
                        .max(Comparator.naturalOrder()).orElse(null);
                var failures = latest.stream().filter(n -> Objects.equals(n.startedAt(), lastStart))
                        .filter(n -> n.status() == NodeExecutionStatus.FAILED)
                        .filter(n -> run.errorCode() == null || run.errorCode().equals(n.errorCode())).toList();
                candidate = failures.size() == 1 ? failures.getFirst() : null;
            }
        }
        if (candidate == null || candidate.status() != NodeExecutionStatus.FAILED || candidate.id() == null) return null;
        return run.errorCode() == null || run.errorCode().equals(candidate.errorCode()) ? candidate : null;
    }

    public static boolean targetsCurrent(RunView run, AuditView transition, String route) {
        if (transition == null || !"transition_applied".equals(transition.eventType())
                || !Objects.equals(run.id(), transition.runId()) || transition.payloadJson() == null
                || transition.nodeExecutionId() == null || run.currentNodeId() == null) return false;
        try {
            var payload = JSON.readTree(transition.payloadJson());
            return run.currentNodeId().equals(payload.path("target_node_id").asText())
                    && (route == null || route.equals(payload.path("transition").asText()));
        } catch (JsonProcessingException ignored) {
            return false;
        }
    }

    public static boolean isInterrupted(NodeExecutionStatus status, Boolean currentLine) {
        return status == NodeExecutionStatus.CRASHED && Boolean.TRUE.equals(currentLine);
    }

    private static boolean terminalInSnapshot(RunView run) {
        if (run.currentNodeId() == null || run.flowSnapshotJson() == null) return false;
        try {
            for (var node : JSON.readTree(run.flowSnapshotJson()).path("nodes")) {
                if (run.currentNodeId().equals(node.path("id").asText())) {
                    return NodeKind.TERMINAL.equalsIgnoreCase(node.path("node_kind").asText(node.path("type").asText()));
                }
            }
        } catch (JsonProcessingException ignored) {
            // Missing or malformed snapshots cannot establish a terminal transition.
        }
        return false;
    }

    public static String retryRejection(RunView run, Collection<String> retryCodes) {
        if (startFailure(run)) {
            return "Run start failed; create a new Run instead of continuing it";
        }
        if (run.benchmarkProtected()) return "Protected benchmark Run cannot be retried";
        if (run.debugMode()) return "DEBUG_CONTINUATION_REQUIRED";
        if (run.status() != RunStatus.FAILED) return "Retry is allowed only for failed runs";
        if (run.clearedAt() != null) {
            return "Run workspace was cleaned: node retry is unavailable, restart the whole flow instead";
        }
        String code = TextUtil.normalize(run.errorCode());
        if (code.isBlank() || retryCodes.stream().map(TextUtil::normalize).noneMatch(code::equals)) {
            return "Retry is not supported for error code: " + run.errorCode();
        }
        return null;
    }

    public static boolean retryCheckpointAvailable(RunView run, NodeView failed) {
        return failed != null && executable(failed.nodeKind())
                && RunCheckpoint.available(run.perAttemptCheckpoints(), failed.preAttemptSha(), failed.checkpointRef());
    }

    public static boolean canRecover(RunView run, NodeView interrupted) {
        if (run.status() != RunStatus.CRASHED || run.debugMode() || run.clearedAt() != null
                || startFailure(run)) return false;
        // A crash between steps has no interrupted workspace to roll back. For interrupted
        // AI and command nodes the owner's verifyCheckpoint requires PER_ATTEMPT.
        return interrupted == null || !executable(interrupted.nodeKind())
                || (run.perAttemptCheckpoints() && retryCheckpointAvailable(run, interrupted));
    }

    public static boolean executable(String kind) {
        return NodeKind.AI.equalsIgnoreCase(kind) || NodeKind.COMMAND.equalsIgnoreCase(kind);
    }

    public static boolean canRetryPublication(RunView run) {
        return run.status() == RunStatus.PUBLISH_FAILED && run.clearedAt() == null
                && (!run.benchmarkProtected() || run.launchSource() == RunLaunchSource.BENCHMARK);
    }
}
