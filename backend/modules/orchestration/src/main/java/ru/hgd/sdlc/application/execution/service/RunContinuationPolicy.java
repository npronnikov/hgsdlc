package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.NodeView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.AuditView;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunStartFailure;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Read-only hints for the console. The owner checks the actual workspace, adapters and ownership. */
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

    private static boolean isInterrupted(NodeExecutionStatus status, Boolean currentLine) {
        return status == NodeExecutionStatus.CRASHED && Boolean.TRUE.equals(currentLine);
    }

    private static boolean terminalInSnapshot(RunView run) {
        if (run.currentNodeId() == null || run.flowSnapshotJson() == null) return false;
        try {
            for (var node : JSON.readTree(run.flowSnapshotJson()).path("nodes")) {
                if (run.currentNodeId().equals(node.path("id").asText())) {
                    return NodeKind.TERMINAL.equals(TextUtil.normalize(node.path("node_kind").asText(node.path("type").asText())));
                }
            }
        } catch (JsonProcessingException ignored) {
            // Missing or malformed snapshots cannot establish a terminal transition.
        }
        return false;
    }

    public static boolean canRetry(RunView run, List<NodeView> nodes, NodeView source, Collection<String> retryCodes) {
        if (run.status() != RunStatus.FAILED || run.clearedAt() != null || run.benchmarkProtected()
                || run.debugMode() || startFailure(run) || source == null || !executable(source.nodeKind())
                || !hasCheckpoint(run, source)) return false;
        String code = TextUtil.normalize(run.errorCode());
        if (code.isBlank() || retryCodes.stream().map(TextUtil::normalize).noneMatch(code::equals)) return false;

        // RunManualRetryPreparation selects by start order, while diagnosis can follow an audit
        // transition. Only offer retry if the owner would restore the attempt shown to the user.
        NodeView latest = null;
        for (NodeView node : nodes.reversed()) {
            if (!Objects.equals(run.id(), node.runId()) || node.status() != NodeExecutionStatus.FAILED
                    || !run.errorCode().equals(node.errorCode())) continue;
            if (!run.perAttemptCheckpoints()) return source.id().equals(node.id());
            if (!Boolean.TRUE.equals(node.currentLine())) continue;
            if (latest == null) latest = node;
            if (Objects.equals(run.currentNodeId(), node.nodeId())) return source.id().equals(node.id());
        }
        return latest != null && source.id().equals(latest.id()) && terminalInSnapshot(run);
    }

    private static boolean hasCheckpoint(RunView run, NodeView node) {
        return TextUtil.trimToNull(node.preAttemptSha()) != null
                && (!run.perAttemptCheckpoints() || TextUtil.trimToNull(node.checkpointRef()) != null);
    }

    public static boolean canRecover(RunView run, NodeView interrupted) {
        if (run.status() != RunStatus.CRASHED || run.debugMode() || run.clearedAt() != null
                || startFailure(run)) return false;
        // A crash between steps has no interrupted workspace to roll back. For interrupted
        // AI and command nodes the owner's verifyCheckpoint requires PER_ATTEMPT.
        return interrupted == null || !executable(interrupted.nodeKind())
                || (run.perAttemptCheckpoints() && hasCheckpoint(run, interrupted));
    }

    private static boolean executable(String kind) {
        return NodeKind.AI.equalsIgnoreCase(kind) || NodeKind.COMMAND.equalsIgnoreCase(kind);
    }

    public static boolean canRetryPublication(RunView run) {
        return run.status() == RunStatus.PUBLISH_FAILED && run.clearedAt() == null
                && (!run.benchmarkProtected() || run.launchSource() == RunLaunchSource.BENCHMARK);
    }
}
