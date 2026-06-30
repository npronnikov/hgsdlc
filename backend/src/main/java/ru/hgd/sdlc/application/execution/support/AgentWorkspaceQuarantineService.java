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
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Component
public class AgentWorkspaceQuarantineService {

    private static final Logger log = LoggerFactory.getLogger(AgentWorkspaceQuarantineService.class);
    private static final String MANIFEST_VERSION = "1";
    private static final String KIND_TRACKED_ORIGINAL = "TRACKED_ORIGINAL";
    private static final String KIND_UNTRACKED_ORIGINAL = "UNTRACKED_ORIGINAL";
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
        List<QuarantineMove> moves = new ArrayList<>();
        for (PathSpec pathSpec : resolveAgentPaths(agent, quarantineMarkdownRules)) {
            if (pathSpec.quarantineOriginal()) {
                boolean tracked = isTrackedInGit(projectRoot, pathSpec.relativePath());
                changed |= quarantineOriginalIfNeeded(manifest, projectRoot, agent, pathSpec.relativePath(), tracked, moves);
            }
        }
        if (changed) {
            try {
                writeManifest(projectRoot, manifest);
            } catch (RuntimeException ex) {
                // Files were already physically moved into quarantine, but the manifest — the only
                // record restore relies on — failed to persist. Roll the moves back so the project
                // files are not orphaned, then propagate the original failure.
                rollbackQuarantineMoves(projectRoot, moves);
                throw ex;
            }
        }
    }

    public void registerRuntimeOwnedPaths(RunEntity run, Path projectRoot, String requestedAgent) {
        // Runtime-owned agent files are disposable per-node artifacts.
        // Registration is intentionally a no-op in the project-view/runtime-view model.
    }

    public void registerRuntimeOwnedPaths(
            RunEntity run,
            Path projectRoot,
            String requestedAgent,
            boolean includeMarkdownRules
    ) {
        // Runtime-owned agent files are disposable per-node artifacts.
        // Registration is intentionally a no-op in the project-view/runtime-view model.
    }

    public void registerRuntimeOwnedPath(RunEntity run, Path projectRoot, Path relativePath) {
        // Runtime-owned agent files are disposable per-node artifacts.
        // Registration is intentionally a no-op in the project-view/runtime-view model.
    }

    public void prepareGitCleanView(RunEntity run, Path projectRoot) {
        String agent = resolveRunCodingAgent(run);
        if (agent == null) {
            return;
        }
        restoreInternal(projectRoot, agent, true);
        String rulesPolicy = normalizeRulesPolicy(settingsService.getRuntimeAgentRulesPolicy(agent));
        boolean includeMarkdownRules = shouldQuarantineMarkdownRules(rulesPolicy, hasFlowRules(run));
        assertAgentPathsCleanForGit(projectRoot, agent, includeMarkdownRules);
    }

    public void prepareRuntimeView(RunEntity run, Path projectRoot) {
        // Project-owned files are already moved into quarantine by quarantineCurrentAgentWorkspace(...).
        // No additional state transition is needed before runtime materialization.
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
        changed |= restoreOriginals(projectRoot, manifest, agent, KIND_TRACKED_ORIGINAL, strict);
        changed |= restoreOriginals(projectRoot, manifest, agent, KIND_UNTRACKED_ORIGINAL, strict);
        // Paths the runtime materialized where the project had no original (e.g. a
        // freshly created .gigacode with injected skills) must be rolled back to
        // their initial — absent — state, independent of rules_policy. Otherwise the
        // flow would leave its own changes in the agent config dir at commit time.
        changed |= deleteRuntimeOwnedPaths(projectRoot, manifest, agent);
        if (changed) {
            writeManifest(projectRoot, manifest);
        }
    }

    private boolean quarantineOriginalIfNeeded(
            Manifest manifest,
            Path projectRoot,
            String agent,
            Path relativePath,
            boolean tracked,
            List<QuarantineMove> moves
    ) {
        String manifestPath = toManifestPath(relativePath);
        String kind = tracked ? KIND_TRACKED_ORIGINAL : KIND_UNTRACKED_ORIGINAL;
        ManifestEntry existing = findEntry(manifest, agent, kind, manifestPath);
        if (existing != null && STATE_QUARANTINED.equals(existing.state)) {
            return false;
        }

        Path sourcePath = projectRoot.resolve(relativePath).normalize();
        if (!workspacePort.exists(sourcePath)) {
            // No project original to preserve. Record the path as runtime-owned so the
            // matching restore removes whatever the runtime materializes there and the
            // path returns to its initial (absent) state — independent of rules_policy.
            return upsertRuntimeOwnedEntry(manifest, agent, relativePath);
        }

        Path quarantineOriginalRoot = quarantineOriginalRoot(projectRoot);
        Path quarantineTarget = quarantineOriginalRoot.resolve(relativePath).normalize();

        deleteRecursively(quarantineTarget);
        movePath(sourcePath, quarantineTarget);
        moves.add(new QuarantineMove(quarantineTarget, sourcePath, relativePath, tracked));
        if (tracked) {
            cleanGitIndexBestEffort(projectRoot, relativePath);
        }

        ManifestEntry entry = existing == null ? new ManifestEntry() : existing;
        entry.agent = agent;
        entry.kind = kind;
        entry.path = manifestPath;
        entry.quarantinePath = toManifestPath(projectRoot.relativize(quarantineTarget));
        entry.state = STATE_QUARANTINED;
        entry.tracked = tracked;
        if (existing == null) {
            manifest.entries.add(entry);
        }
        return true;
    }

    private void rollbackQuarantineMoves(Path projectRoot, List<QuarantineMove> moves) {
        for (int i = moves.size() - 1; i >= 0; i--) {
            QuarantineMove move = moves.get(i);
            try {
                movePath(move.quarantineTarget(), move.originalPath());
                if (move.tracked()) {
                    restoreGitIndexBestEffort(projectRoot, move.relativePath().toString());
                }
            } catch (RuntimeException ex) {
                // Best-effort rollback: keep undoing the rest and never mask the original failure.
                log.error(
                        "Failed to roll back quarantine move {} -> {}: {}",
                        move.quarantineTarget(),
                        move.originalPath(),
                        ex.getMessage(),
                        ex
                );
            }
        }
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

    private void cleanGitIndexBestEffort(Path projectRoot, Path relativePath) {
        if (projectRoot == null || relativePath == null) {
            return;
        }
        if (!workspacePort.exists(projectRoot.resolve(".git"))) {
            return;
        }
        try {
            runCommand(List.of(
                    "git", "-C", projectRoot.toAbsolutePath().normalize().toString(),
                    "rm", "-rf", "--cached", "--ignore-unmatch",
                    relativePath.toString().replace('\\', '/')
            ));
        } catch (Exception ex) {
            log.warn("Best-effort git index cleanup failed for quarantined path {}: {}", relativePath, ex.getMessage());
        }
    }

    private void restoreGitIndexBestEffort(Path projectRoot, String relativePathStr) {
        if (projectRoot == null || relativePathStr == null || relativePathStr.isBlank()) {
            return;
        }
        if (!workspacePort.exists(projectRoot.resolve(".git"))) {
            return;
        }
        try {
            // Force-add: the restored path was tracked at HEAD and must return to the index even
            // if the coding agent appended it to .gitignore during the run. A plain `git add`
            // silently skips ignored files, leaving the original staged as deleted (and a publish
            // commit would then drop it).
            runCommand(List.of(
                    "git", "-C", projectRoot.toAbsolutePath().normalize().toString(),
                    "add", "-f",
                    relativePathStr.replace('\\', '/')
            ));
        } catch (Exception ex) {
            log.warn("Best-effort git index restore failed for {}: {}", relativePathStr, ex.getMessage());
        }
    }

    private boolean deleteRuntimeOwnedPaths(Path projectRoot, Manifest manifest, String agent) {
        boolean changed = false;
        for (ManifestEntry entry : findEntries(manifest, agent, KIND_RUNTIME_OWNED)) {
            if (hasRestoredOriginal(manifest, agent, entry.path)) {
                continue;
            }
            Path runtimeOwnedPath = projectRoot.resolve(entry.path).normalize();
            if (workspacePort.exists(runtimeOwnedPath)) {
                deleteRecursively(runtimeOwnedPath);
            }
            if (!STATE_RESTORED.equals(entry.state)) {
                entry.state = STATE_RESTORED;
                changed = true;
            }
        }
        return changed;
    }

    private boolean hasRestoredOriginal(Manifest manifest, String agent, String path) {
        return hasRestoredOriginal(manifest, agent, path, KIND_TRACKED_ORIGINAL)
                || hasRestoredOriginal(manifest, agent, path, KIND_UNTRACKED_ORIGINAL);
    }

    private boolean hasRestoredOriginal(Manifest manifest, String agent, String path, String kind) {
        String manifestPath = toManifestPath(path);
        for (ManifestEntry entry : findEntries(manifest, agent, kind)) {
            if (!STATE_RESTORED.equals(entry.state)) {
                continue;
            }
            if (isSameOrDescendantPath(entry.path, manifestPath)) {
                return true;
            }
        }
        return false;
    }

    private boolean isSameOrDescendantPath(String ancestorPath, String candidatePath) {
        String normalizedAncestor = toManifestPath(ancestorPath);
        String normalizedCandidate = toManifestPath(candidatePath);
        return normalizedCandidate.equals(normalizedAncestor)
                || normalizedCandidate.startsWith(normalizedAncestor + "/");
    }

    private boolean restoreOriginals(
            Path projectRoot,
            Manifest manifest,
            String agent,
            String kind,
            boolean strict
    ) {
        boolean changed = false;
        for (ManifestEntry entry : findEntries(manifest, agent, kind)) {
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
            if (workspacePort.exists(target) && !workspacePort.exists(source)) {
                if (strict) {
                    throw new ValidationException("Runtime path exists but tracked original is missing: " + entry.path);
                }
                // Best-effort restore must tolerate a missing quarantine source: log and keep going
                // so the remaining manifest entries are still restored.
                log.warn("Best-effort restore: quarantine source missing for {}, leaving runtime path in place", entry.path);
                continue;
            }
            if (workspacePort.exists(source)) {
                deleteRecursively(target);
                movePath(source, target);
                if (Boolean.TRUE.equals(entry.tracked)) {
                    restoreGitIndexBestEffort(projectRoot, entry.path);
                }
                entry.state = STATE_RESTORED;
                changed = true;
                continue;
            }
            if (strict && KIND_TRACKED_ORIGINAL.equals(kind)) {
                throw new ValidationException("Missing tracked quarantine source for " + entry.path);
            }
            if (strict) {
                throw new ValidationException("Failed to restore quarantined path: " + entry.path);
            }
        }
        return changed;
    }

    private boolean moveTrackedOriginalsBackToQuarantine(Path projectRoot, Manifest manifest, String agent) {
        boolean changed = false;
        for (ManifestEntry entry : findEntries(manifest, agent, KIND_TRACKED_ORIGINAL)) {
            if (!STATE_RESTORED.equals(entry.state)) {
                continue;
            }
            Path target = projectRoot.resolve(entry.path).normalize();
            Path source = projectRoot.resolve(entry.quarantinePath).normalize();
            if (workspacePort.exists(target)) {
                // target may hold the agent's modified version. Always preserve it into the
                // quarantine slot, replacing any stale content there, instead of discarding it.
                if (workspacePort.exists(source)) {
                    deleteRecursively(source);
                }
                movePath(target, source);
                entry.state = STATE_QUARANTINED;
                changed = true;
                continue;
            }
            if (workspacePort.exists(source)) {
                // Nothing at the project path; the quarantine slot already holds the content.
                entry.state = STATE_QUARANTINED;
                changed = true;
            }
        }
        return changed;
    }

    private void assertAgentPathsCleanForGit(Path projectRoot, String agent, boolean includeMarkdownRules) {
        if (!workspacePort.exists(projectRoot.resolve(".git"))) {
            return;
        }
        List<String> command = new ArrayList<>(List.of(
                "git", "-C", projectRoot.toAbsolutePath().normalize().toString(), "status", "--porcelain", "--"
        ));
        boolean hasPaths = false;
        for (PathSpec pathSpec : resolveAgentPaths(agent, includeMarkdownRules)) {
            // Only assert cleanliness for paths that are actually quarantined under the
            // current policy. Paths left in place (e.g. markdown rules under project_only)
            // are intentionally untouched and may legitimately be dirty.
            if (!pathSpec.quarantineOriginal()) {
                continue;
            }
            command.add(pathSpec.relativePath().toString().replace('\\', '/'));
            hasPaths = true;
        }
        if (!hasPaths) {
            return;
        }
        String output = runCommand(command);
        if (TextUtil.trimToNull(output) != null) {
            throw new ValidationException("Agent paths must be clean before git snapshot: " + output.trim());
        }
    }

    private boolean isTrackedInGit(Path projectRoot, Path relativePath) {
        if (!workspacePort.exists(projectRoot.resolve(".git"))) {
            return false;
        }
        String output = runCommand(List.of(
                "git",
                "-C",
                projectRoot.toAbsolutePath().normalize().toString(),
                "ls-files",
                "--",
                relativePath.toString().replace('\\', '/')
        ));
        return TextUtil.trimToNull(output) != null;
    }

    private String runCommand(List<String> command) {
        try {
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            try (InputStream inputStream = process.getInputStream()) {
                int exitCode = process.waitFor();
                String output = new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
                if (exitCode != 0) {
                    return "";
                }
                return output;
            }
        } catch (IOException ex) {
            throw new ValidationException("Failed to run git command: " + String.join(" ", command));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ValidationException("Interrupted while running git command: " + String.join(" ", command));
        }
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
            case "qwen", "claude", "gigacode", "codex" -> normalized;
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

    private record QuarantineMove(Path quarantineTarget, Path originalPath, Path relativePath, boolean tracked) {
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
        public Boolean tracked;
    }
}
