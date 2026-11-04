package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;
import ru.hgd.sdlc.application.catalog.workflow.result.ExecutionContextEntry;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.execution.result.HumanInputEditableArtifact;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

@Component
public class HumanInputArtifactResolver {

    private final ArtifactPathResolver artifactPathResolver;
    private final RunWorkspacePaths runWorkspacePaths;
    private final ExecutionArtifactVersionRepository artifactVersionRepository;
    private final ActiveArtifactVersionResolver activeVersions;
    private final WorkspacePort workspacePort;
    private final ObjectMapper objectMapper;

    @Autowired
    public HumanInputArtifactResolver(
            ArtifactPathResolver artifactPathResolver,
            RunWorkspacePaths runWorkspacePaths,
            ExecutionArtifactVersionRepository artifactVersionRepository,
            WorkspacePort workspacePort,
            ObjectMapper objectMapper,
            ActiveArtifactVersionResolver activeVersions
    ) {
        this.artifactPathResolver = artifactPathResolver;
        this.runWorkspacePaths = runWorkspacePaths;
        this.artifactVersionRepository = artifactVersionRepository;
        this.workspacePort = workspacePort;
        this.objectMapper = objectMapper;
        this.activeVersions = activeVersions;
    }

    public HumanInputArtifactResolver(ArtifactPathResolver artifactPathResolver, RunWorkspacePaths runWorkspacePaths,
            ExecutionArtifactVersionRepository artifactVersionRepository, WorkspacePort workspacePort,
            ObjectMapper objectMapper) {
        this(artifactPathResolver, runWorkspacePaths, artifactVersionRepository, workspacePort, objectMapper, null);
    }

    public List<HumanInputEditableArtifact> resolve(
            RunEntity run,
            NodeModel humanInputNode,
            NodeExecutionEntity execution
    ) {
        FlowModel flowModel = parseFlowSnapshot(run);
        Map<String, NodeModel> nodesById = flowModel.getNodes() == null
                ? Map.of()
                : flowModel.getNodes().stream()
                        .filter((candidate) -> candidate != null && candidate.getId() != null
                                && !candidate.getId().isBlank())
                        .collect(java.util.stream.Collectors.toMap(NodeModel::getId, Function.identity(), (a, b) -> a));
        List<HumanInputEditableArtifact> result = new ArrayList<>();
        List<ExecutionContextEntry> entries = humanInputNode.getExecutionContext() == null ? List.of()
                : humanInputNode.getExecutionContext();
        for (ExecutionContextEntry entry : entries) {
            if (entry == null) {
                continue;
            }
            String type = TextUtil.normalize(entry.getType());
            if (!"artifact_ref".equals(type)) {
                continue;
            }
            String scope = artifactPathResolver.defaultScope(entry.getScope());
            if (!"run".equals(scope)) {
                continue;
            }
            String sourceNodeId = TextUtil.trimToNull(entry.getNodeId());
            String artifactPath = TextUtil.trimToNull(entry.getPath());
            if (sourceNodeId == null || artifactPath == null) {
                continue;
            }
            NodeModel sourceNode = nodesById.get(sourceNodeId);
            if (sourceNode == null) {
                continue;
            }
            if (!Boolean.TRUE.equals(entry.getModifiable())) {
                continue;
            }
            if (!artifactPathResolver.isProducedArtifactDeclared(sourceNode, artifactPath, scope)) {
                continue;
            }
            Path sourcePath = artifactPathResolver.resolveArtifactRefPath(run, sourceNodeId, scope, artifactPath);
            if (sourcePath == null || !workspacePort.exists(sourcePath) || workspacePort.isDirectory(sourcePath)) {
                if (run.usesPerAttemptCheckpoints() && Boolean.TRUE.equals(entry.getRequired())) {
                    throw new RunStepService.NodeFailureException("MISSING_EXECUTION_CONTEXT",
                            "Required human_input artifact_ref is missing: " + artifactPath, false);
                }
                continue;
            }
            ArtifactVersionEntity sourceVersion = (run.usesPerAttemptCheckpoints()
                    ? activeVersions.latestActiveByNodeAndKey(run.getId(), sourceNodeId,
                            artifactPathResolver.artifactKeyForPath(artifactPath))
                    : artifactVersionRepository.findByRunIdAndNodeIdAndArtifactKey(run.getId(), sourceNodeId,
                            artifactPathResolver.artifactKeyForPath(artifactPath))).orElse(null);
            if (run.usesPerAttemptCheckpoints() && sourceVersion == null) {
                if (Boolean.TRUE.equals(entry.getRequired())) {
                    throw new RunStepService.NodeFailureException("MISSING_EXECUTION_CONTEXT",
                            "Required human_input artifact version is missing: " + artifactPath, false);
                }
                continue;
            }
            result.add(new HumanInputEditableArtifact(
                    artifactPathResolver.artifactKeyForPath(artifactPath),
                    artifactPath,
                    "run",
                    Boolean.TRUE.equals(entry.getRequired()),
                    sourceNodeId,
                    sourcePath.toString(),
                    sourceVersion == null ? null : sourceVersion.getId().toString()));
        }
        return result;
    }

    private FlowModel parseFlowSnapshot(RunEntity run) {
        try {
            return objectMapper.readValue(run.getFlowSnapshotJson(), FlowModel.class);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Invalid run flow_snapshot_json");
        }
    }
}
