package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class CheckpointAudit {
    private CheckpointAudit() {}

    static Map<String, RepositoryEvidence> read(ExecutionAuditEventRepository auditEventRepository,
            JsonPayloads jsonPayloads, UUID runId, UUID executionId) {
        if (auditEventRepository == null) {
            throw new ConflictException("Checkpoint audit repository is unavailable");
        }
        Map<String, RepositoryEvidence> evidence = null;
        for (var event : auditEventRepository.findByRunIdOrderBySequenceNoAsc(runId)) {
            if (!executionId.equals(event.getNodeExecutionId())
                    || !("checkpoint_created".equals(event.getEventType())
                            || "checkpoint_loaded".equals(event.getEventType()))) continue;
            var payload = jsonPayloads.parseMap(event.getPayloadJson());
            Object raw = payload.get("repositories");
            if (!(raw instanceof List<?> repositories)) {
                throw new ConflictException("Checkpoint repository audit is malformed");
            }
            var found = new LinkedHashMap<String, RepositoryEvidence>();
            for (Object item : repositories) {
                if (!(item instanceof Map<?, ?> repository)) {
                    throw new ConflictException("Checkpoint repository audit is malformed");
                }
                Object alias = repository.get("alias");
                Object sha = repository.get("pre_attempt_sha");
                Object ref = repository.get("checkpoint_ref");
                if (!(alias instanceof String aliasValue) || !(sha instanceof String shaValue)
                        || !(ref instanceof String refValue)
                        || found.put(aliasValue, new RepositoryEvidence(shaValue, refValue)) != null) {
                    throw new ConflictException("Checkpoint repository audit is malformed");
                }
            }
            if (evidence == null) {
                evidence = found;
            } else if (!evidence.equals(found)) {
                throw new ConflictException("Checkpoint audit changed for target execution");
            }
        }
        if (evidence == null) throw new ConflictException("Checkpoint audit is missing for target execution");
        return evidence;
    }

    record RepositoryEvidence(String sha, String ref) {}
}
