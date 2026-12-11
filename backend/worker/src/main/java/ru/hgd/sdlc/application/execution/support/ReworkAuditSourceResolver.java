package ru.hgd.sdlc.application.execution.support;

import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

@Component
public class ReworkAuditSourceResolver {
    private final ExecutionAuditEventRepository audits;
    private final JsonPayloads jsonPayloads;

    public ReworkAuditSourceResolver(ExecutionAuditEventRepository audits, JsonPayloads jsonPayloads) {
        this.audits = audits;
        this.jsonPayloads = jsonPayloads;
    }

    public Optional<Source> latestForTarget(UUID runId, String targetNodeId) {
        return audits.findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(runId, "revisit_requested")
                .flatMap(event -> sourceForTarget(event, targetNodeId));
    }

    public Optional<Source> forAttempt(RunEntity run, String targetNodeId, NodeExecutionEntity attempt) {
        if (run.getStatus() == RunStatus.QUEUED && attempt.getStartedAt() == null) {
            return findForAttempt(run.getId(), targetNodeId, null);
        }
        return forAttempt(run.getId(), targetNodeId, attempt.getId());
    }

    public Optional<Source> forAttempt(UUID runId, String targetNodeId, UUID attemptId) {
        return findForAttempt(runId, targetNodeId, attemptId);
    }

    private Optional<Source> findForAttempt(UUID runId, String targetNodeId, UUID attemptId) {
        var latest = audits.findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(runId, "revisit_requested");
        if (latest.isEmpty()) {
            return Optional.empty();
        }
        var source = sourceForTarget(latest.get(), targetNodeId);
        if (source.isEmpty()) {
            return Optional.empty();
        }
        for (var event : audits.findByRunIdOrderBySequenceNoAsc(runId)) {
            if (event.getSequenceNo() <= latest.get().getSequenceNo()
                    || !"node_execution_started".equals(event.getEventType())) {
                continue;
            }
            if (attemptId == null) {
                return Optional.empty();
            }
            if (targetNodeId.equals(jsonPayloads.parseMap(event.getPayloadJson()).get("node_id"))) {
                return attemptId.equals(event.getNodeExecutionId()) ? source : Optional.empty();
            }
        }
        return attemptId == null ? source : Optional.empty();
    }

    private Optional<Source> sourceForTarget(AuditEventEntity event, String targetNodeId) {
        var payload = jsonPayloads.parseMap(event.getPayloadJson());
        if (!targetNodeId.equals(payload.get("target_node_id")) || payload.get("target_execution_id") == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(new Source(UUID.fromString(String.valueOf(payload.get("target_execution_id"))),
                    Boolean.TRUE.equals(payload.get("keep_changes")),
                    payload.get("session_policy") == null ? null : String.valueOf(payload.get("session_policy"))));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    public record Source(UUID targetExecutionId, boolean keepChanges, String sessionPolicy) {}
}
