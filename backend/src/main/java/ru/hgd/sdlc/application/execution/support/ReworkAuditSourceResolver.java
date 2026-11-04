package ru.hgd.sdlc.application.execution.support;

import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;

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
                .flatMap(event -> {
                    var payload = jsonPayloads.parseMap(event.getPayloadJson());
                    if (!targetNodeId.equals(payload.get("target_node_id"))) return Optional.empty();
                    Object id = payload.get("target_execution_id");
                    if (id == null) return Optional.empty();
                    try {
                        return Optional.of(new Source(UUID.fromString(String.valueOf(id)),
                                Boolean.TRUE.equals(payload.get("keep_changes")),
                                payload.get("session_policy") == null ? null
                                        : String.valueOf(payload.get("session_policy"))));
                    } catch (IllegalArgumentException ex) {
                        return Optional.empty();
                    }
                });
    }

    public Optional<Source> forAttempt(UUID runId, String targetNodeId, UUID attemptId) {
        var latest = audits.findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(runId, "revisit_requested");
        Optional<Source> source = latestForTarget(runId, targetNodeId);
        if (source.isEmpty() || latest.isEmpty()) return Optional.empty();
        for (var event : audits.findByRunIdOrderBySequenceNoAsc(runId)) {
            if (event.getSequenceNo() <= latest.get().getSequenceNo()
                    || !"node_execution_started".equals(event.getEventType())) continue;
            if (targetNodeId.equals(jsonPayloads.parseMap(event.getPayloadJson()).get("node_id"))) {
                return attemptId.equals(event.getNodeExecutionId()) ? source : Optional.empty();
            }
        }
        return Optional.empty();
    }

    public record Source(UUID targetExecutionId, boolean keepChanges, String sessionPolicy) {}
}
