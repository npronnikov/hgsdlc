package ru.hgd.sdlc.application.execution.service;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.ArtifactDownload.Failure;
import ru.hgd.sdlc.application.execution.result.ArtifactDownload.Reason;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.NotFoundException;

/** Call after authorizing the gate. The API and owner use the same gate-opening snapshot. */
@Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
public class GateArtifactSelection {
    private final ExecutionRunRepository runs;
    private final ExecutionGateInstanceRepository gates;
    private final ExecutionNodeExecutionRepository attempts;
    private final ExecutionArtifactVersionRepository versions;
    private final JsonPayloads json;

    public GateArtifactSelection(ExecutionRunRepository runs, ExecutionGateInstanceRepository gates,
            ExecutionNodeExecutionRepository attempts, ExecutionArtifactVersionRepository versions, JsonPayloads json) {
        this.runs = runs;
        this.gates = gates;
        this.attempts = attempts;
        this.versions = versions;
        this.json = json;
    }

    /** Only this projection may be returned on a gate card. */
    public record VisibleArtifact(UUID artifactVersionId, UUID nodeExecutionId, String filename, Long sizeBytes) {}

    /** Copy mutable row fields before filesystem I/O. Only use this record for internal comparisons. */
    public record Selection(UUID runId, UUID projectId, UUID gateId, long gateVersion, UUID gateExecutionId,
                            UUID artifactVersionId, UUID producerExecutionId, int producerAttempt,
                            String producerNodeId, String workspaceRoot, ArtifactScope scope, String path,
                            String checksum, Long size, int versionNo, Instant createdAt, String filename) {}

    private record Opening(RunEntity run, GateInstanceEntity gate, Map<String, Object> payload) {}

    public List<VisibleArtifact> visible(UUID runId, UUID gateId, long expectedGateVersion) {
        var opening = opening(runId, gateId, expectedGateVersion);
        var visible = new ArrayList<VisibleArtifact>();
        for (var artifact : versions.findByRunIdOrderByCreatedAtDesc(runId)) {
            var selected = select(opening, artifact);
            if (selected != null && !republished(opening, artifact) && hasMetadata(selected)) {
                visible.add(new VisibleArtifact(artifact.getId(), artifact.getNodeExecutionId(), selected.filename(), selected.size()));
            }
        }
        return List.copyOf(visible);
    }

    public Selection require(UUID runId, UUID gateId, UUID artifactVersionId, long expectedGateVersion) {
        var opening = opening(runId, gateId, expectedGateVersion);
        var artifact = versions.findById(artifactVersionId).orElseThrow(GateArtifactSelection::hidden);
        var selected = select(opening, artifact);
        if (selected == null) throw hidden();
        if (republished(opening, artifact)) throw new Failure(Reason.ARTIFACT_VERSION_MISMATCH);
        if (!hasMetadata(selected)) throw new Failure(Reason.CONTENT_UNAVAILABLE);
        return selected;
    }

    private static boolean hasMetadata(Selection selected) {
        return selected.size() != null && selected.size() >= 0
                && selected.checksum() != null && selected.checksum().matches("[A-Fa-f0-9]{64}");
    }

    private static NotFoundException hidden() {
        return new NotFoundException("Artifact not found");
    }

    private Opening opening(UUID runId, UUID gateId, long version) {
        var gate = gates.findById(gateId).filter(row -> runId.equals(row.getRunId())).orElseThrow(GateArtifactSelection::hidden);
        var run = runs.findById(runId).orElseThrow(GateArtifactSelection::hidden);
        var current = gates.findFirstByRunIdAndStatusInOrderByOpenedAtDesc(runId, RunReadQueryService.OPEN_GATE_STATUSES);
        if (gate.getResourceVersion() != version || gate.getClosedAt() != null || run.getClearedAt() != null
                || run.getStatus() != RunStatus.WAITING_GATE && run.getStatus() != RunStatus.HUMAN_TAKEOVER
                || !Objects.equals(run.getCurrentNodeId(), gate.getNodeId())
                || !RunReadQueryService.OPEN_GATE_STATUSES.contains(gate.getStatus())
                || current.filter(active -> active.getId().equals(gateId)).isEmpty()) {
            throw new Failure(Reason.GATE_VERSION_CONFLICT);
        }
        attempts.findByIdAndRunId(gate.getNodeExecutionId(), runId)
                .filter(row -> gate.getNodeId().equals(row.getNodeId()) && !Boolean.FALSE.equals(row.getCurrentLine())
                        && row.getStatus() == NodeExecutionStatus.WAITING_GATE)
                .orElseThrow(() -> new Failure(Reason.GATE_VERSION_CONFLICT));
        return new Opening(run, gate, json.parseMap(gate.getPayloadJson()));
    }

    private Selection select(Opening opening, ArtifactVersionEntity artifact) {
        var run = opening.run();
        var gate = opening.gate();
        if (!run.getId().equals(artifact.getRunId()) || artifact.getPath() == null
                || artifact.getNodeExecutionId() == null || artifact.getScope() == null) return null;
        Path path;
        try {
            path = Path.of(artifact.getPath());
        } catch (InvalidPathException invalid) {
            return null;
        }
        if (!path.isAbsolute() || !path.equals(path.normalize()) || path.getFileName() == null
                || !onCard(opening, artifact, path)) return null;
        var producer = attempts.findByIdAndRunId(artifact.getNodeExecutionId(), run.getId())
                .filter(row -> row.getNodeId().equals(artifact.getNodeId()) && !Boolean.FALSE.equals(row.getCurrentLine()))
                .orElse(null);
        if (producer == null || producer.getStatus() != NodeExecutionStatus.SUCCEEDED
                || producer.getId().equals(gate.getNodeExecutionId())) return null;
        String filename = path.getFileName().toString().replaceAll("[\\p{Cntrl}/\\\\:]", "_");
        if (filename.isBlank()) filename = "artifact.bin";
        return new Selection(run.getId(), run.getProjectId(), gate.getId(), gate.getResourceVersion(),
                gate.getNodeExecutionId(), artifact.getId(), producer.getId(), producer.getAttemptNo(), producer.getNodeId(),
                run.getWorkspaceRoot(), artifact.getScope(), artifact.getPath(), artifact.getChecksum(),
                artifact.getSizeBytes(), artifact.getVersionNo(), artifact.getCreatedAt(), filename);
    }

    private static boolean republished(Opening opening, ArtifactVersionEntity artifact) {
        // The same version row can be updated in place. Never silently follow it to a new publication.
        return artifact.getCreatedAt() == null || opening.gate().getOpenedAt() == null
                || artifact.getCreatedAt().isAfter(opening.gate().getOpenedAt());
    }

    private static boolean onCard(Opening opening, ArtifactVersionEntity artifact, Path path) {
        var payload = opening.payload();
        String id = artifact.getId().toString();
        if (id.equals(payload.get("input_artifact_version_id"))) {
            return artifact.getArtifactKey().equals(payload.get("input_artifact_key"))
                    && artifact.getPath().equals(payload.get("input_artifact_path"));
        }
        if (payload.get("human_input_artifacts") instanceof List<?> inputs) {
            for (var input : inputs) {
                if (input instanceof Map<?, ?> item && id.equals(item.get("source_artifact_version_id"))) {
                    return artifact.getScope() == ArtifactScope.RUN && artifact.getArtifactKey().equals(item.get("artifact_key"))
                            && artifact.getPath().equals(item.get("source_path"))
                            && artifact.getNodeId().equals(item.get("source_node_id"));
                }
            }
        }
        if (payload.get("execution_context_artifacts") instanceof List<?> context) {
            for (var entry : context) {
                if (entry instanceof Map<?, ?> item && artifact.getPath().equals(item.get("path"))
                        && artifact.getArtifactKey().equals(item.get("artifact_key"))
                        && artifact.getNodeId().equals(item.get("source_node_id"))) return true;
            }
        }
        if (artifact.getScope() != ArtifactScope.RUN || !(payload.get("run_scope_changes") instanceof List<?> changes)
                || opening.run().getWorkspaceRoot() == null) return false;
        var root = Path.of(opening.run().getWorkspaceRoot()).resolve(".hgsdlc").toAbsolutePath().normalize();
        if (!path.startsWith(root)) return false;
        String relative = root.relativize(path).toString().replace('\\', '/');
        return changes.stream().anyMatch(value -> value instanceof Map<?, ?> file
                && "present".equals(file.get("status")) && relative.equals(file.get("path"))
                && file.get("size_bytes") instanceof Number size && Long.valueOf(size.longValue()).equals(artifact.getSizeBytes())
                && file.get("checksum") instanceof String sha && artifact.getChecksum() != null
                && (sha.equals(artifact.getChecksum()) || sha.startsWith("sha256-bytes-v1:" + artifact.getChecksum() + ":")));
    }
}
