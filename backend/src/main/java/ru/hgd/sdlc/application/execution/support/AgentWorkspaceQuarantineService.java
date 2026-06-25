package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Component
public class AgentWorkspaceQuarantineService {

    private static final Logger log = LoggerFactory.getLogger(AgentWorkspaceQuarantineService.class);
    private static final String MANIFEST_VERSION = "1";
    private static final String KIND_ORIGINAL = "ORIGINAL";
    private static final String KIND_RUNTIME_OWNED = "RUNTIME_OWNED";
    private static final String STATE_QUARANTINED = "QUARANTINED";
    private static final String STATE_RESTORED = "RESTORED";
    private static final String STATE_REGISTERED = "REGISTERED";

    private final WorkspacePort workspacePort;
    private final ObjectMapper objectMapper;
    private final SettingsService settingsService;

    public AgentWorkspaceQuarantineService(
            WorkspacePort workspacePort,
            ObjectMapper objectMapper,
            SettingsService settingsService
    ) {
        this.workspacePort = workspacePort;
        this.objectMapper = objectMapper;
        this.settingsService = settingsService;
    }

    public void quarantineCurrentAgentWorkspace(RunEntity run, Path projectRoot) {
        String agent = resolveRunCodingAgent(run);
        if (agent == null) {
            return;
        }
        String rulesPolicy = settingsService.getRuntimeAgentRulesPolicy(agent);
        quarantineCurrentAgentWorkspace(run, projectRoot, rulesPolicy);
    }

    public void quarantineCurrentAgentWorkspace(RunEntity run, Path projectRoot, String rulesPolicy) {
        String agent = resolveRunCodingAgent(run);
        if (agent == null) {
            return;
        }
        String normalizedRulesPolicy = normalizeRulesPolicy(rulesPolicy);
        boolean flowHasRules = hasFlowRules(run);
        boolean quarantineMarkdownRules = shouldQuarantineMarkdownRules(normalizedRulesPolicy, flowHasRules);
        Manifest manifest = readManifest(projectRoot);
        boolean changed = false;
        for (PathSpec pathSpec : resolveAgentPaths(agent, quarantineMarkdownRules)) {
            changed |= upsertRuntimeOwnedEntry(manifest, agent, pathSpec.relativePath());
            if (pathSpec.quarantineOriginal()) {
                changed |= quarantineOriginalIfNeeded(manifest, projectRoot, agent, pathSpec.relativePath());
            }
        }
        if (changed) {
            writeManifest(projectRoot, manifest);
        }
    }

    public void registerRuntimeOwnedPaths(RunEntity run, Path projectRoot, String requestedAgent) {
        String agent = normalizeAgent(requestedAgent);
        if (agent == null) {
            agent = resolveRunCodingAgent(run);
        }
        if (agent == null) {
            return;
        }
        String rulesPolicy = settingsService.getRuntimeAgentRulesPolicy(agent);
        String normalizedRulesPolicy = normalizeRulesPolicy(rulesPolicy);
        boolean flowHasRules = hasFlowRules(run);
        boolean includeMarkdownRules = shouldQuarantineMarkdownRules(normalizedRulesPolicy, flowHasRules);
        registerRuntimeOwnedPaths(run, projectRoot, requestedAgent, includeMarkdownRules);
    }

    public void registerRuntimeOwnedPaths(
            RunEntity run,
            Path projectRoot,
            String requestedAgent,
            boolean includeMarkdownRules
    ) {
        String agent = normalizeAgent(requestedAgent);
        if (agent == null) {
            agent = resolveRunCodingAgent(run);
        }
        if (agent == null) {
            return;
        }
        Manifest manifest = readManifest(projectRoot);
        boolean changed = false;
        for (PathSpec pathSpec : resolveAgentPaths(agent, includeMarkdownRules)) {
            changed |= upsertRuntimeOwnedEntry(manifest, agent, pathSpec.relativePath());
        }
        if (changed) {
            writeManifest(projectRoot, manifest);
        }
    }

    public void restoreForPublish(RunEntity run, Path projectRoot) {
        String agent = resolveRunCodingAgent(run);
        if (agent == null) {
            return;
        }
        restoreInternal(projectRoot, agent, true);
    }

    public void restoreBestEffort(RunEntity run, Path projectRoot) {
        String agent = resolveRunCodingAgent(run);
        if (agent == null) {
            return;
        }
        try {
            restoreInternal(projectRoot, agent, false);
        } catch (Exception ex) {
            log.warn(
                    "Best-effort quarantine restore failed for run_id={} coding_agent={} root={}",
                    run == null ? null : run.getId(),
                    agent,
                    projectRoot,
                    ex
            );
        }
    }

    private void restoreInternal(Path projectRoot, String agent, boolean strict) {
        Manifest manifest = readManifest(projectRoot);
        boolean changed = false;

        List<ManifestEntry> runtimeOwnedEntries = findEntries(manifest, agent, KIND_RUNTIME_OWNED);
        for (ManifestEntry entry : runtimeOwnedEntries) {
            ManifestEntry originalEntry = findEntry(manifest, agent, KIND_ORIGINAL, entry.path);
            if (originalEntry != null && STATE_RESTORED.equals(originalEntry.state)) {
                continue;
            }
            Path runtimeOwnedPath = projectRoot.resolve(entry.path).normalize();
            deleteRecursively(runtimeOwnedPath);
        }

        List<ManifestEntry> originalEntries = findEntries(manifest, agent, KIND_ORIGINAL);
        for (ManifestEntry entry : originalEntries) {
            if (STATE_RESTORED.equals(entry.state)) {
                continue;
            }
            if (TextUtil.trimToNull(entry.quarantinePath) == null) {
                if (strict) {
                    throw new ValidationException("Quarantine manifest is missing quarantine_path for " + entry.path);
                }
                continue;
            }
            Path source = projectRoot.resolve(entry.quarantinePath).normalize();
            Path target = projectRoot.resolve(entry.path).normalize();
            if (workspacePort.exists(source)) {
                movePath(source, target);
                entry.state = STATE_RESTORED;
                changed = true;
                continue;
            }
            if (workspacePort.exists(target)) {
                entry.state = STATE_RESTORED;
                changed = true;
                continue;
            }
            if (strict) {
                throw new ValidationException("Failed to restore quarantined path: " + entry.path);
            }
        }

        if (changed) {
            writeManifest(projectRoot, manifest);
        }
    }

    private boolean quarantineOriginalIfNeeded(Manifest manifest, Path projectRoot, String agent, Path relativePath) {
        String manifestPath = toManifestPath(relativePath);
        ManifestEntry existing = findEntry(manifest, agent, KIND_ORIGINAL, manifestPath);
        if (existing != null && STATE_QUARANTINED.equals(existing.state)) {
            return false;
        }

        Path sourcePath = projectRoot.resolve(relativePath).normalize();
        if (!workspacePort.exists(sourcePath)) {
            return false;
        }

        Path quarantineOriginalRoot = quarantineOriginalRoot(projectRoot);
        Path quarantineTarget = quarantineOriginalRoot.resolve(relativePath).normalize();

        deleteRecursively(quarantineTarget);
        movePath(sourcePath, quarantineTarget);

        ManifestEntry entry = existing == null ? new ManifestEntry() : existing;
        entry.agent = agent;
        entry.kind = KIND_ORIGINAL;
        entry.path = manifestPath;
        entry.quarantinePath = toManifestPath(projectRoot.relativize(quarantineTarget));
        entry.state = STATE_QUARANTINED;
        if (existing == null) {
            manifest.entries.add(entry);
        }
        return true;
    }

    private boolean upsertRuntimeOwnedEntry(Manifest manifest, String agent, Path relativePath) {
        String manifestPath = toManifestPath(relativePath);
        ManifestEntry existing = findEntry(manifest, agent, KIND_RUNTIME_OWNED, manifestPath);
        if (existing != null) {
            return false;
        }
        ManifestEntry entry = new ManifestEntry();
        entry.agent = agent;
        entry.kind = KIND_RUNTIME_OWNED;
        entry.path = manifestPath;
        entry.state = STATE_REGISTERED;
        manifest.entries.add(entry);
        return true;
    }

    private Manifest readManifest(Path projectRoot) {
        Path manifestPath = manifestPath(projectRoot);
        if (!workspacePort.exists(manifestPath)) {
            return new Manifest();
        }
        try {
            String raw = workspacePort.readString(manifestPath, StandardCharsets.UTF_8);
            Manifest manifest = objectMapper.readValue(raw, Manifest.class);
            if (manifest == null) {
                return new Manifest();
            }
            if (manifest.entries == null) {
                manifest.entries = new ArrayList<>();
            }
            return manifest;
        } catch (IOException ex) {
            throw new ValidationException("Failed to read quarantine manifest: " + manifestPath);
        }
    }

    private void writeManifest(Path projectRoot, Manifest manifest) {
        Path manifestPath = manifestPath(projectRoot);
        try {
            workspacePort.createDirectories(manifestPath.getParent());
            String payload = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(manifest);
            workspacePort.writeString(manifestPath, payload + "\n", StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new ValidationException("Failed to write quarantine manifest: " + manifestPath);
        }
    }

    private List<ManifestEntry> findEntries(Manifest manifest, String agent, String kind) {
        if (manifest == null || manifest.entries == null || manifest.entries.isEmpty()) {
            return List.of();
        }
        List<ManifestEntry> result = new ArrayList<>();
        for (ManifestEntry entry : manifest.entries) {
            if (entry == null) {
                continue;
            }
            if (!agent.equals(normalizeAgent(entry.agent))) {
                continue;
            }
            if (!kind.equals(entry.kind)) {
                continue;
            }
            if (TextUtil.trimToNull(entry.path) == null) {
                continue;
            }
            result.add(entry);
        }
        return result;
    }

    private ManifestEntry findEntry(Manifest manifest, String agent, String kind, String path) {
        if (manifest == null || manifest.entries == null || manifest.entries.isEmpty()) {
            return null;
        }
        for (ManifestEntry entry : manifest.entries) {
            if (entry == null) {
                continue;
            }
            if (!agent.equals(normalizeAgent(entry.agent))) {
                continue;
            }
            if (!kind.equals(entry.kind)) {
                continue;
            }
            if (!path.equals(toManifestPath(entry.path))) {
                continue;
            }
            return entry;
        }
        return null;
    }

    private List<PathSpec> resolveAgentPaths(String codingAgent, boolean includeMarkdownRules) {
        return switch (codingAgent) {
            case "qwen" -> List.of(
                    new PathSpec(Path.of(".qwen"), true),
                    new PathSpec(Path.of("QWEN.md"), includeMarkdownRules),
                    new PathSpec(Path.of("AGENT.md"), includeMarkdownRules)
            );
            case "claude" -> List.of(
                    new PathSpec(Path.of(".claude"), true),
                    new PathSpec(Path.of("CLAUDE.md"), includeMarkdownRules),
                    new PathSpec(Path.of("AGENT.md"), includeMarkdownRules)
            );
            case "gigacode" -> List.of(
                    new PathSpec(Path.of(".gigacode"), true),
                    new PathSpec(Path.of("GIGACODE.md"), includeMarkdownRules),
                    new PathSpec(Path.of("AGENT.md"), includeMarkdownRules)
            );
            case "codex" -> List.of(
                    new PathSpec(Path.of(".codex"), true),
                    new PathSpec(Path.of("CODEX.md"), includeMarkdownRules),
                    new PathSpec(Path.of("AGENTS.md"), includeMarkdownRules),
                    new PathSpec(Path.of("AGENT.md"), includeMarkdownRules)
            );
            default -> List.of();
        };
    }

    private boolean shouldQuarantineMarkdownRules(String rulesPolicy, boolean flowHasRules) {
        return switch (rulesPolicy) {
            case "flow_only" -> true;
            case "project_only" -> false;
            case "smart" -> flowHasRules;
            default -> throw new ValidationException("rules_policy must be flow_only, project_only or smart");
        };
    }

    private String normalizeRulesPolicy(String rulesPolicy) {
        String normalized = TextUtil.normalize(rulesPolicy);
        if (normalized.isBlank()) {
            return "smart";
        }
        if ("flow_only".equals(normalized) || "project_only".equals(normalized) || "smart".equals(normalized)) {
            return normalized;
        }
        throw new ValidationException("rules_policy must be flow_only, project_only or smart");
    }

    private boolean hasFlowRules(RunEntity run) {
        if (run == null) {
            return false;
        }
        String flowJson = TextUtil.trimToNull(run.getFlowSnapshotJson());
        if (flowJson == null) {
            return false;
        }
        try {
            Map<?, ?> flow = objectMapper.readValue(flowJson, Map.class);
            Object refsValue = flow.get("rule_refs");
            if (!(refsValue instanceof List<?> refs)) {
                return false;
            }
            for (Object ref : refs) {
                if (ref instanceof String refValue && !refValue.isBlank()) {
                    return true;
                }
            }
            return false;
        } catch (Exception ignored) {
            return false;
        }
    }

    private String resolveRunCodingAgent(RunEntity run) {
        if (run == null) {
            return normalizeAgent(settingsService.getRuntimeCodingAgent());
        }
        String flowJson = TextUtil.trimToNull(run.getFlowSnapshotJson());
        if (flowJson != null) {
            try {
                Map<?, ?> flow = objectMapper.readValue(flowJson, Map.class);
                Object rawValue = flow.get("coding_agent");
                if (rawValue instanceof String value) {
                    String normalized = normalizeAgent(value);
                    if (normalized != null) {
                        return normalized;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        String runtimeAgent = normalizeAgent(settingsService.getRuntimeCodingAgent());
        if (runtimeAgent != null) {
            return runtimeAgent;
        }
        return "qwen";
    }

    private String normalizeAgent(String rawValue) {
        String normalized = TextUtil.normalize(rawValue);
        if (normalized.isBlank()) {
            return null;
        }
        return switch (normalized) {
            case "qwen", "claude", "gigacode", "codex", "opencode" -> normalized;
            default -> null;
        };
    }

    private String toManifestPath(Path path) {
        if (path == null) {
            return "";
        }
        return toManifestPath(path.toString());
    }

    private String toManifestPath(String rawPath) {
        String normalized = TextUtil.trimToNull(rawPath);
        if (normalized == null) {
            return "";
        }
        String unixStyle = normalized.replace('\\', '/');
        while (unixStyle.startsWith("./")) {
            unixStyle = unixStyle.substring(2);
        }
        return unixStyle;
    }

    private Path quarantineRoot(Path projectRoot) {
        return projectRoot.resolve(".hgsdlc").resolve("quarantine").normalize();
    }

    private Path quarantineOriginalRoot(Path projectRoot) {
        return quarantineRoot(projectRoot).resolve("original").normalize();
    }

    private Path manifestPath(Path projectRoot) {
        return quarantineRoot(projectRoot).resolve("quarantine.json").normalize();
    }

    private void movePath(Path source, Path target) {
        copyPath(source, target);
        deleteRecursively(source);
    }

    private void copyPath(Path source, Path target) {
        try {
            if (!workspacePort.exists(source)) {
                return;
            }
            if (workspacePort.isDirectory(source)) {
                workspacePort.createDirectories(target);
                List<Path> regularFiles = workspacePort.listRegularFilesRecursively(source);
                for (Path file : regularFiles) {
                    Path relative = source.relativize(file);
                    Path destination = target.resolve(relative).normalize();
                    if (destination.getParent() != null) {
                        workspacePort.createDirectories(destination.getParent());
                    }
                    workspacePort.copy(
                            file,
                            destination,
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.COPY_ATTRIBUTES
                    );
                }
                return;
            }
            if (target.getParent() != null) {
                workspacePort.createDirectories(target.getParent());
            }
            workspacePort.copy(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
        } catch (IOException ex) {
            throw new ValidationException("Failed to copy path from " + source + " to " + target);
        }
    }

    private void deleteRecursively(Path path) {
        try {
            if (!workspacePort.exists(path)) {
                return;
            }
            if (!workspacePort.isDirectory(path)) {
                workspacePort.deleteIfExists(path);
                return;
            }
            for (Path descendant : workspacePort.listDescendantsReverse(path)) {
                workspacePort.deleteIfExists(descendant);
            }
            workspacePort.deleteIfExists(path);
        } catch (IOException ex) {
            throw new ValidationException("Failed to delete path: " + path);
        }
    }

    private record PathSpec(Path relativePath, boolean quarantineOriginal) {
    }

    public static final class Manifest {
        public String version = MANIFEST_VERSION;
        public List<ManifestEntry> entries = new ArrayList<>();
    }

    public static final class ManifestEntry {
        public String agent;
        public String kind;
        public String path;
        public String quarantinePath;
        public String state;
    }
}
