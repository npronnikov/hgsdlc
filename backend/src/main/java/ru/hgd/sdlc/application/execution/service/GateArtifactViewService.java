package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.GateArtifactContentResult;
import ru.hgd.sdlc.application.execution.result.GateArtifactDiffResult;
import ru.hgd.sdlc.application.execution.result.GateArtifactRawResult;
import ru.hgd.sdlc.application.execution.result.HumanInputEditableArtifact;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.execution.support.ContentHashing;
import ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService;
import ru.hgd.sdlc.application.execution.support.HumanInputArtifactResolver;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;

/**
 * Resolves an editable artifact by {@code artifactKey} from a human_input gate and serves
 * source-vs-current diff, current content (+ hash + language), and raw bytes. Read-only;
 * no REST layer here.
 */
@Service
public class GateArtifactViewService {

    static final long MAX_CONTENT_BYTES = 1_048_576;

    private final ExecutionGateInstanceRepository gateRepository;
    private final ExecutionRunRepository runRepository;
    private final ExecutionNodeExecutionRepository nodeExecutionRepository;
    private final ExecutionArtifactVersionRepository artifactVersionRepository;
    private final HumanInputArtifactResolver humanInputArtifactResolver;
    private final ArtifactPathResolver artifactPathResolver;
    private final GateDecisionPolicyService gateDecisionPolicyService;
    private final WorkspacePort workspacePort;
    private final ObjectMapper objectMapper;

    public GateArtifactViewService(
            ExecutionGateInstanceRepository gateRepository,
            ExecutionRunRepository runRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository,
            ExecutionArtifactVersionRepository artifactVersionRepository,
            HumanInputArtifactResolver humanInputArtifactResolver,
            ArtifactPathResolver artifactPathResolver,
            GateDecisionPolicyService gateDecisionPolicyService,
            WorkspacePort workspacePort,
            ObjectMapper objectMapper
    ) {
        this.gateRepository = gateRepository;
        this.runRepository = runRepository;
        this.nodeExecutionRepository = nodeExecutionRepository;
        this.artifactVersionRepository = artifactVersionRepository;
        this.humanInputArtifactResolver = humanInputArtifactResolver;
        this.artifactPathResolver = artifactPathResolver;
        this.gateDecisionPolicyService = gateDecisionPolicyService;
        this.workspacePort = workspacePort;
        this.objectMapper = objectMapper;
    }

    private record Ctx(RunEntity run, NodeExecutionEntity execution, HumanInputEditableArtifact artifact) {}

    private Ctx resolve(UUID gateId, String key) {
        GateInstanceEntity gate = gateRepository.findById(gateId)
                .orElseThrow(() -> new NotFoundException("Gate not found: " + gateId));
        RunEntity run = runRepository.findById(gate.getRunId())
                .orElseThrow(() -> new NotFoundException("Run not found: " + gate.getRunId()));
        NodeExecutionEntity execution = nodeExecutionRepository.findById(gate.getNodeExecutionId())
                .orElseThrow(() -> new ValidationException("Gate execution not found: " + gate.getNodeExecutionId()));
        FlowModel flowModel = gateDecisionPolicyService.parseFlowSnapshot(run);
        NodeModel node = gateDecisionPolicyService.requireNode(flowModel, gate.getNodeId());
        HumanInputEditableArtifact artifact = humanInputArtifactResolver.resolve(run, node, execution).stream()
                .filter((a) -> key.equals(a.artifactKey()))
                .findFirst()
                .orElseThrow(() -> new NotFoundException("Editable artifact not found: " + key));
        return new Ctx(run, execution, artifact);
    }

    private Path currentPath(Ctx ctx) {
        return artifactPathResolver.resolveProducedArtifactPath(
                ctx.run(), ctx.execution(), ctx.artifact().scope(), ctx.artifact().path());
    }

    private Path sourcePath(Ctx ctx) {
        // Prefer the recorded source artifact version's path; fall back to the artifact's sourcePath.
        String versionId = ctx.artifact().sourceArtifactVersionId();
        if (versionId != null && !versionId.isBlank()) {
            try {
                Path fromVersion = artifactVersionRepository.findById(UUID.fromString(versionId))
                        .map((v) -> Path.of(v.getPath()))
                        .orElse(null);
                if (fromVersion != null) {
                    return fromVersion;
                }
            } catch (IllegalArgumentException ignored) {
                // not a uuid — fall through to sourcePath()
            }
        }
        String sp = ctx.artifact().sourcePath();
        return (sp == null || sp.isBlank()) ? null : Path.of(sp);
    }

    private String readTextOrEmpty(Path path) {
        if (path == null || !workspacePort.exists(path) || workspacePort.isDirectory(path)) {
            return "";
        }
        try {
            long size = workspacePort.size(path);
            if (size > MAX_CONTENT_BYTES) {
                return "";
            }
            return workspacePort.readString(path, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new ValidationException("Failed to read artifact content: " + path);
        }
    }

    private boolean isBinary(Path path) {
        try {
            if (path == null || !workspacePort.exists(path) || workspacePort.isDirectory(path)) {
                return false;
            }
            long size = Math.min(workspacePort.size(path), 8192);
            if (size <= 0) {
                return false;
            }
            WorkspacePort.ReadChunkResult chunk = workspacePort.readChunk(path, 0L, (int) size);
            byte[] data = chunk.data();
            for (int i = 0; i < chunk.bytesRead(); i++) {
                if (data[i] == 0) {
                    return true;
                }
            }
            return false;
        } catch (IOException ex) {
            return false;
        }
    }

    private boolean tooLarge(Path path) {
        try {
            return path != null && workspacePort.exists(path) && !workspacePort.isDirectory(path)
                    && workspacePort.size(path) > MAX_CONTENT_BYTES;
        } catch (IOException ex) {
            return false;
        }
    }

    public GateArtifactDiffResult artifactDiff(UUID gateId, String key) {
        Ctx ctx = resolve(gateId, key);
        Path current = currentPath(ctx);
        Path source = sourcePath(ctx);
        boolean binary = isBinary(current) || isBinary(source);
        boolean tooLarge = tooLarge(current) || tooLarge(source);
        if (binary || tooLarge) {
            return new GateArtifactDiffResult(key, "", "", binary, tooLarge);
        }
        return new GateArtifactDiffResult(key, readTextOrEmpty(source), readTextOrEmpty(current), false, false);
    }

    public GateArtifactContentResult artifactContent(UUID gateId, String key) {
        Ctx ctx = resolve(gateId, key);
        Path current = currentPath(ctx);
        if (isBinary(current)) {
            return new GateArtifactContentResult(key, null, null, languageFor(ctx.artifact().path()), true, false);
        }
        if (tooLarge(current)) {
            return new GateArtifactContentResult(key, null, null, languageFor(ctx.artifact().path()), false, true);
        }
        String content = readTextOrEmpty(current);
        return new GateArtifactContentResult(key, content, ContentHashing.sha256Hex(content),
                languageFor(ctx.artifact().path()), false, false);
    }

    public GateArtifactRawResult artifactRaw(UUID gateId, String key) {
        Ctx ctx = resolve(gateId, key);
        Path current = currentPath(ctx);
        if (current == null || !workspacePort.exists(current) || workspacePort.isDirectory(current)) {
            throw new NotFoundException("Artifact file not found: " + key);
        }
        try {
            byte[] bytes = workspacePort.readAllBytes(current);
            return new GateArtifactRawResult(bytes, contentTypeFor(ctx.artifact().path()));
        } catch (IOException ex) {
            throw new ValidationException("Failed to read artifact bytes: " + key);
        }
    }

    private String languageFor(String path) {
        String p = path == null ? "" : path.toLowerCase();
        if (p.endsWith(".md") || p.endsWith(".markdown")) return "markdown";
        if (p.endsWith(".json")) return "json";
        if (p.endsWith(".java")) return "java";
        if (p.endsWith(".yml") || p.endsWith(".yaml")) return "yaml";
        if (p.endsWith(".mmd")) return "mermaid";
        return "plaintext";
    }

    private String contentTypeFor(String path) {
        String p = path == null ? "" : path.toLowerCase();
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".jpg") || p.endsWith(".jpeg")) return "image/jpeg";
        if (p.endsWith(".gif")) return "image/gif";
        return "application/octet-stream";
    }
}
