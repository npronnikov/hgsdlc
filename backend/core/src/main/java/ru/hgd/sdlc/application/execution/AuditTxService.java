package ru.hgd.sdlc.application.execution;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
public class AuditTxService {
    private static final Logger log = LoggerFactory.getLogger(AuditTxService.class);

    private final ExecutionAuditEventRepository auditEventRepository;
    private final ExecutionArtifactVersionRepository artifactVersionRepository;
    private final ExecutionRunRepository runRepository;
    private final JsonPayloads jsonPayloads;

    public AuditTxService(
            ExecutionAuditEventRepository auditEventRepository,
            ExecutionArtifactVersionRepository artifactVersionRepository,
            ExecutionRunRepository runRepository,
            JsonPayloads jsonPayloads
    ) {
        this.auditEventRepository = auditEventRepository;
        this.artifactVersionRepository = artifactVersionRepository;
        this.runRepository = runRepository;
        this.jsonPayloads = jsonPayloads;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public AuditEventEntity appendAudit(
            UUID runId,
            UUID nodeExecutionId,
            UUID gateId,
            String eventType,
            ActorType actorType,
            String actorId,
            Object payload
    ) {
        return persistAudit(runId, nodeExecutionId, gateId, eventType, actorType, actorId, payload, Instant.now());
    }

    /** Input Rework already owns the run and gate locks; do not suspend that transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public AuditEventEntity appendAuditInCurrentTransaction(UUID runId, UUID nodeExecutionId, UUID gateId,
            String eventType, ActorType actorType, String actorId, Object payload) {
        return persistAudit(runId, nodeExecutionId, gateId, eventType, actorType, actorId, payload, Instant.now());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public AuditEventEntity appendAuditInCurrentTransaction(UUID runId, UUID nodeExecutionId, UUID gateId,
            String eventType, ActorType actorType, String actorId, Object payload, Instant eventTime) {
        return persistAudit(runId, nodeExecutionId, gateId, eventType, actorType, actorId, payload, eventTime);
    }

    private AuditEventEntity persistAudit(UUID runId, UUID nodeExecutionId, UUID gateId, String eventType,
            ActorType actorType, String actorId, Object payload, Instant eventTime) {
        AuditEventEntity event = AuditEventEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeExecutionId(nodeExecutionId)
                .gateId(gateId)
                .eventType(eventType)
                .eventTime(eventTime)
                .actorType(actorType)
                .actorId(actorId)
                .payloadJson(payload == null ? null : jsonPayloads.toJson(payload))
                .build();
        AuditEventEntity saved = auditEventRepository.save(event);
        logAuditEvent(saved);
        return saved;
    }

    /** Текст поля полезной нагрузки последнего события запуска этого типа; пусто, если события или поля нет. */
    public Optional<String> lastPayloadText(UUID runId, String eventType, String key) {
        Optional<AuditEventEntity> latest = auditEventRepository
                .findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(runId, eventType);
        if (latest.isEmpty() || latest.get().getPayloadJson() == null || latest.get().getPayloadJson().isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(jsonPayloads.parseMap(latest.get().getPayloadJson()).get(key))
                    .filter(String.class::isInstance).map(String.class::cast);
        } catch (ValidationException unreadable) {
            log.debug("audit_payload_unreadable run_id={} event_type={}", runId, eventType);
            return Optional.empty();
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ArtifactVersionEntity recordArtifactVersion(
            UUID runId,
            String nodeId,
            String artifactKey,
            String path,
            ArtifactScope scope,
            ArtifactKind kind,
            String checksum,
            long sizeBytes
    ) {
        return recordArtifactVersionInTransaction(
                runId, null, nodeId, artifactKey, path, scope, kind, checksum, sizeBytes);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ArtifactVersionEntity recordArtifactVersion(
            UUID runId,
            UUID nodeExecutionId,
            String nodeId,
            String artifactKey,
            String path,
            ArtifactScope scope,
            ArtifactKind kind,
            String checksum,
            long sizeBytes
    ) {
        return recordArtifactVersionInTransaction(
                runId, java.util.Objects.requireNonNull(nodeExecutionId), nodeId, artifactKey,
                path, scope, kind, checksum, sizeBytes);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public ArtifactVersionEntity recordArtifactVersionInCurrentTransaction(UUID runId, UUID nodeExecutionId,
            String nodeId, String artifactKey, String path, ArtifactScope scope, ArtifactKind kind,
            String checksum, long sizeBytes) {
        return recordArtifactVersionInTransaction(runId, java.util.Objects.requireNonNull(nodeExecutionId),
                nodeId, artifactKey, path, scope, kind, checksum, sizeBytes);
    }

    private ArtifactVersionEntity recordArtifactVersionInTransaction(
            UUID runId,
            UUID nodeExecutionId,
            String nodeId,
            String artifactKey,
            String path,
            ArtifactScope scope,
            ArtifactKind kind,
            String checksum,
            long sizeBytes
    ) {
        if (nodeExecutionId != null) {
            // The run row exists before artifacts and serializes MAX(version_no) across attempts.
            runRepository.findByIdForUpdate(runId)
                    .orElseThrow(() -> new IllegalStateException("Run not found: " + runId));
        }
        String identityKey = nodeExecutionId == null ? "legacy" : nodeExecutionId.toString();
        Optional<ArtifactVersionEntity> existingOpt = artifactVersionRepository.findByRunIdAndNodeIdAndArtifactKeyAndIdentityKey(
                runId,
                nodeId,
                artifactKey,
                identityKey
        );
        boolean isUpdate = existingOpt.isPresent();
        ArtifactVersionEntity artifact;
        if (existingOpt.isPresent()) {
            artifact = existingOpt.get();
            artifact.setNodeId(nodeId);
            artifact.setPath(path);
            artifact.setScope(scope);
            artifact.setKind(kind);
            artifact.setChecksum(checksum);
            artifact.setSizeBytes(sizeBytes);
            artifact.setVersionNo(nodeExecutionId == null
                    ? artifact.getVersionNo() + 1
                    : artifactVersionRepository.findMaxVersionNoByRunIdAndNodeIdAndArtifactKey(runId, nodeId, artifactKey) + 1);
            artifact.setCreatedAt(Instant.now());
        } else {
            artifact = ArtifactVersionEntity.builder()
                    .id(UUID.randomUUID())
                    .runId(runId)
                    .nodeId(nodeId)
                    .artifactKey(artifactKey)
                    .nodeExecutionId(nodeExecutionId)
                    .identityKey(identityKey)
                    .path(path)
                    .scope(scope)
                    .kind(kind)
                    .checksum(checksum)
                    .sizeBytes(sizeBytes)
                    .versionNo(nodeExecutionId == null ? 1
                            : artifactVersionRepository.findMaxVersionNoByRunIdAndNodeIdAndArtifactKey(runId, nodeId, artifactKey) + 1)
                    .createdAt(Instant.now())
                    .build();
        }
        artifactVersionRepository.save(artifact);
        String eventType = isUpdate ? "artifact_version_updated" : "artifact_version_created";
        appendAudit(
                runId,
                null,
                null,
                eventType,
                ActorType.SYSTEM,
                "runtime",
                jsonPayloads.mapOf(
                        "artifact_version_id", artifact.getId(),
                        "artifact_key", artifact.getArtifactKey(),
                        "path", artifact.getPath(),
                        "scope", artifact.getScope().name().toLowerCase(Locale.ROOT),
                        "kind", artifact.getKind().name().toLowerCase(Locale.ROOT),
                        "version_no", artifact.getVersionNo()
                )
        );
        return artifact;
    }

    private void logAuditEvent(AuditEventEntity event) {
        log.info(
                "runtime_event seq={} run_id={} event_type={} actor_type={} actor_id={} node_execution_id={} gate_id={} payload={}",
                event.getSequenceNo(),
                event.getRunId(),
                event.getEventType(),
                event.getActorType().name().toLowerCase(Locale.ROOT),
                event.getActorId(),
                event.getNodeExecutionId(),
                event.getGateId(),
                event.getPayloadJson() == null ? "{}" : TextUtil.truncate(event.getPayloadJson(), 16000)
        );
    }
}
