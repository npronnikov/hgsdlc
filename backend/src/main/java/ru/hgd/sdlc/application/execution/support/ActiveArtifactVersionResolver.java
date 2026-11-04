package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Component
public class ActiveArtifactVersionResolver {
    private final ExecutionArtifactVersionRepository versions;
    private final ExecutionRunRepository runs;
    private final CurrentRunLineService currentLine;

    public ActiveArtifactVersionResolver(ExecutionArtifactVersionRepository versions, ExecutionRunRepository runs,
            CurrentRunLineService currentLine) {
        this.versions = versions;
        this.runs = runs;
        this.currentLine = currentLine;
    }

    public Optional<ArtifactVersionEntity> latestActiveByKey(UUID runId, String artifactKey) {
        if (!isPerAttempt(runId)) {
            return versions.findFirstByRunIdAndArtifactKeyOrderByCreatedAtDesc(runId, artifactKey);
        }
        Map<String, Optional<UUID>> producerIds = new HashMap<>();
        return versions.findActiveByRunIdAndArtifactKey(runId, artifactKey).stream()
                .filter(version -> isLatestActiveProducer(runId, version, producerIds)).findFirst();
    }

    public Optional<ArtifactVersionEntity> latestActiveByNodeAndKey(UUID runId, String nodeId, String artifactKey) {
        if (!isPerAttempt(runId)) {
            return versions.findByRunIdAndNodeIdAndArtifactKey(runId, nodeId, artifactKey);
        }
        UUID executionId = currentLine.latestActiveSucceeded(runId, nodeId)
                .map(execution -> execution.getId()).orElse(null);
        if (executionId == null) {
            return Optional.empty();
        }
        return versions.findActiveByRunIdAndNodeIdAndArtifactKey(runId, nodeId, artifactKey).stream()
                .filter(version -> executionId.equals(version.getNodeExecutionId())).findFirst();
    }

    public List<ArtifactVersionEntity> activeProducedByNode(UUID runId, String nodeId) {
        if (!isPerAttempt(runId)) {
            return versions.findByRunIdAndNodeIdAndKind(runId, nodeId, ArtifactKind.PRODUCED);
        }
        return currentLine.latestActiveSucceeded(runId, nodeId)
                .map(execution -> producedByExecution(execution.getId())).orElse(List.of());
    }

    public List<ArtifactVersionEntity> producedByExecution(UUID nodeExecutionId) {
        return versions.findProducedByNodeExecutionId(nodeExecutionId);
    }

    public List<ArtifactVersionEntity> readableByExecution(UUID nodeExecutionId) {
        return versions.findByNodeExecutionId(nodeExecutionId);
    }

    public List<ArtifactVersionEntity> activeProducedByRun(UUID runId) {
        if (!isPerAttempt(runId)) {
            return versions.findByRunIdOrderByCreatedAtDesc(runId).stream()
                    .filter(version -> version.getKind() == ArtifactKind.PRODUCED).toList();
        }
        Map<String, Optional<UUID>> producerIds = new HashMap<>();
        return versions.findActiveProducedByRunId(runId).stream()
                .filter(version -> isLatestActiveProducer(runId, version, producerIds)).toList();
    }

    private boolean isLatestActiveProducer(UUID runId, ArtifactVersionEntity version,
            Map<String, Optional<UUID>> producerIds) {
        return producerIds.computeIfAbsent(version.getNodeId(), nodeId ->
                        currentLine.latestActiveSucceeded(runId, nodeId).map(execution -> execution.getId()))
                .map(id -> id.equals(version.getNodeExecutionId())).orElse(false);
    }

    private boolean isPerAttempt(UUID runId) {
        return runs.findById(runId).map(RunEntity::usesPerAttemptCheckpoints).orElse(false);
    }
}
