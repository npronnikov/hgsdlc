package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.result.GitChangeEntry;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Reusable, gate-agnostic git review operations for a run workspace.
 *
 * <p>Extracted from {@code GitReviewService} so both the human gate review and the run-level
 * code editor share one implementation of change listing, diffing and file content reading.
 * Behavior is intentionally identical to the original gate logic; the only generalization is the
 * {@link DiffBase}, which selects the comparison baseline:
 * <ul>
 *   <li>{@link WorkingTreeBase} — compares a ref (e.g. {@code HEAD} or a run base SHA) against the
 *       current working tree, including untracked files. Used by gate review (HEAD) and the run
 *       code editor (run base SHA).</li>
 *   <li>{@link RangeBase} — compares two commits ({@code base..head}); no untracked files. Used by
 *       gate takeover review.</li>
 * </ul>
 */
@Component
public class RunGitReviewCore {

    static final long MAX_FILE_PREVIEW_BYTES = 1_000_000L;
    private static final int BINARY_PROBE_BYTES = 8000;

    private final GitOperationProperties gitOperationProperties;
    private final RunWorkspacePaths runWorkspacePaths;
    private final ProcessExecutionPort processExecutionPort;
    private final WorkspacePort workspacePort;
    private final ObjectMapper objectMapper;
    private final ProducedArtifactPaths producedArtifactPaths;

    public RunGitReviewCore(
            GitOperationProperties gitOperationProperties,
            RunWorkspacePaths runWorkspacePaths,
            ProcessExecutionPort processExecutionPort,
            WorkspacePort workspacePort,
            ObjectMapper objectMapper,
            ProducedArtifactPaths producedArtifactPaths
    ) {
        this.gitOperationProperties = gitOperationProperties;
        this.runWorkspacePaths = runWorkspacePaths;
        this.processExecutionPort = processExecutionPort;
        this.workspacePort = workspacePort;
        this.objectMapper = objectMapper;
        this.producedArtifactPaths = producedArtifactPaths;
    }

    /** Comparison baseline for change listing and diffing. */
    public sealed interface DiffBase permits WorkingTreeBase, RangeBase {}

    /** Compare {@code ref} (e.g. {@code HEAD} or a base SHA) against the working tree, with untracked. */
    public record WorkingTreeBase(String ref) implements DiffBase {}

    /** Compare two commits {@code baseRef..headRef}; untracked files are not included. */
    public record RangeBase(String baseRef, String headRef) implements DiffBase {}

    /** Diff of a single file: sanitized path, unified patch, and both sides' content. */
    public record FileDiff(String path, String patch, String originalContent, String modifiedContent) {}

    // .hgsdlc/** — приватная директория рантайма (промпт-контекст нод, снапшоты step-summary и т.п.).
    // Она по-прежнему исключается из КОММИТОВ (":(top,exclude).hgsdlc/**" в RunBranchSyncService,
    // CheckpointService, GateApproveCommitService, RunPublishService), но начиная с этой задачи
    // display != commit: список изменений гейта/code-редактора её больше не скрывает — пользователь
    // должен видеть рантайм-артефакты в ревью, просто они не попадут в его репозиторий на approve
    // (см. docs/superpowers/specs/2026-07-05-hgsdlc-visibility-produced-artifacts-design.md).
    public List<GitChangeEntry> listChanges(RunEntity run, DiffBase base) {
        return listChanges(run, defaultRepositoryWorkspace(run), base);
    }

    public List<GitChangeEntry> listChanges(RunEntity run, RunRepositoryWorkspace repository, DiffBase base) {
        Set<String> producedSet = producedArtifactPaths.declaredForRun(run);
        return base instanceof RangeBase range
                ? listRangeChanges(run, repository, range.baseRef(), range.headRef(), producedSet)
                : listWorkingTreeChanges(run, repository, ((WorkingTreeBase) base).ref(), producedSet);
    }

    /**
     * Whether a change path matches the run's declared {@code produced_artifacts} union.
     *
     * <p>Matching rules:
     * <ul>
     *   <li>exact string equality — covers {@code scope=project} entries, which are already
     *       workspace-root-relative and match the change path as-is.</li>
     *   <li>run-scope prefix/suffix match — {@link ProducedArtifactPaths} returns {@code scope=run}
     *       entries as the attempt-agnostic {@code .hgsdlc/nodes/<nodeId>/<path>} (the attempt number
     *       is only known per node-execution, not for a statically declared node), while the actual
     *       materialized file lives at {@code .hgsdlc/nodes/<nodeId>/attempt-<n>/<path>}. A declared
     *       entry therefore matches a change path when the change path starts with the declared
     *       entry's {@code .hgsdlc/nodes/<nodeId>/} prefix and ends with the declared entry's
     *       {@code <path>} suffix (with an attempt segment — {@code attempt-<n>} — in between).</li>
     * </ul>
     *
     * <p>Package-private (not {@code private}) so {@link RunCodeViewService} can reuse the identical
     * matching semantics for the code tree's {@code produced} flag instead of duplicating this logic.
     */
    static boolean isProduced(String changePath, Set<String> producedSet) {
        if (changePath == null || producedSet.isEmpty()) {
            return false;
        }
        if (producedSet.contains(changePath)) {
            return true;
        }
        for (String declared : producedSet) {
            if (matchesRunScopeArtifact(changePath, declared)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesRunScopeArtifact(String changePath, String declared) {
        if (!declared.startsWith(".hgsdlc/nodes/")) {
            return false;
        }
        // declared = ".hgsdlc/nodes/<nodeId>/<path>" — split into the node prefix
        // (".hgsdlc/nodes/<nodeId>/") and the declared artifact's relative <path> suffix.
        String remainder = declared.substring(".hgsdlc/nodes/".length());
        int slashIndex = remainder.indexOf('/');
        if (slashIndex < 0) {
            return false;
        }
        String nodeId = remainder.substring(0, slashIndex);
        String declaredRelativePath = remainder.substring(slashIndex + 1);
        if (declaredRelativePath.isEmpty()) {
            return false;
        }
        String nodePrefix = ".hgsdlc/nodes/" + nodeId + "/";
        if (!changePath.startsWith(nodePrefix)) {
            return false;
        }
        // changePath = ".hgsdlc/nodes/<nodeId>/attempt-<n>/<path>" — strip the node prefix, then
        // require the remaining segment to be "attempt-<n>/<declaredRelativePath>".
        String afterNodePrefix = changePath.substring(nodePrefix.length());
        int attemptSlashIndex = afterNodePrefix.indexOf('/');
        if (attemptSlashIndex < 0) {
            return false;
        }
        String attemptSegment = afterNodePrefix.substring(0, attemptSlashIndex);
        String afterAttemptSegment = afterNodePrefix.substring(attemptSlashIndex + 1);
        return attemptSegment.startsWith("attempt-") && afterAttemptSegment.equals(declaredRelativePath);
    }

    public FileDiff buildFileDiff(RunEntity run, DiffBase base, String path) {
        return buildFileDiff(run, defaultRepositoryWorkspace(run), base, path);
    }

    public FileDiff buildFileDiff(RunEntity run, RunRepositoryWorkspace repository, DiffBase base, String path) {
        String sanitizedPath = sanitizePath(path);
        if (base instanceof RangeBase range) {
            CommandResult diffResult = runGitQuery(
                    run,
                    repository.root(),
                    List.of(
                            "git", "diff", "--no-color", "--find-renames",
                            range.baseRef() + ".." + range.headRef(),
                            "--", sanitizedPath
                    )
            );
            if (diffResult.exitCode() != 0) {
                throw new ValidationException("Failed to read git diff for path: " + sanitizedPath);
            }
            return new FileDiff(
                    sanitizedPath,
                    diffResult.stdout() == null ? "" : diffResult.stdout(),
                    readRevisionFileContent(run, repository, range.baseRef(), sanitizedPath),
                    readRevisionFileContent(run, repository, range.headRef(), sanitizedPath)
            );
        }

        String ref = ((WorkingTreeBase) base).ref();
        // Validate an HTML source before asking Git for the working-tree patch.
        String htmlContent = isHtmlPath(sanitizedPath) ? readCurrentFileContent(run, repository, sanitizedPath) : null;
        CommandResult diffResult = runGitQuery(
                run,
                repository.root(),
                List.of("git", "diff", "--no-color", "--find-renames", ref, "--", sanitizedPath)
        );
        if (diffResult.exitCode() != 0) {
            throw new ValidationException("Failed to read git diff for path: " + sanitizedPath);
        }
        String patch = diffResult.stdout();
        if (patch == null || patch.isBlank()) {
            if (isUntrackedPath(run, repository, sanitizedPath)) {
                CommandResult untrackedDiff = runGitQuery(
                        run,
                        repository.root(),
                        List.of("git", "diff", "--no-color", "--no-index", "--", "/dev/null", sanitizedPath)
                );
                if (untrackedDiff.exitCode() == 0 || untrackedDiff.exitCode() == 1) {
                    patch = untrackedDiff.stdout();
                } else {
                    throw new ValidationException("Failed to read git diff for path: " + sanitizedPath);
                }
            }
        }
        return new FileDiff(
                sanitizedPath,
                patch == null ? "" : patch,
                readRevisionFileContent(run, repository, ref, sanitizedPath),
                htmlContent != null ? htmlContent : readCurrentFileContent(run, repository, sanitizedPath)
        );
    }

    private List<GitChangeEntry> listWorkingTreeChanges(
            RunEntity run,
            RunRepositoryWorkspace repository,
            String ref,
            Set<String> producedSet
    ) {
        CommandResult trackedResult = runGitQuery(
                run,
                repository.root(),
                List.of("git", "diff", "--name-status", "--find-renames", ref, "--")
        );
        if (trackedResult.exitCode() != 0) {
            throw new ValidationException("Failed to read tracked git changes for run: " + run.getId());
        }
        List<TrackedChange> trackedChanges = parseTrackedChanges(trackedResult.stdout());

        String excludedAgentPrefix = resolveExcludedAgentPrefix(run);
        if (excludedAgentPrefix != null && !trackedChanges.isEmpty()) {
            trackedChanges = trackedChanges.stream()
                    .filter((item) -> !isAgentWorkspacePath(item.path(), excludedAgentPrefix))
                    .toList();
        }
        CommandResult numstatResult = runGitQuery(
                run,
                repository.root(),
                List.of("git", "diff", "--numstat", "--find-renames", ref, "--")
        );
        if (numstatResult.exitCode() != 0) {
            throw new ValidationException("Failed to read git numstat for run: " + run.getId());
        }
        Map<String, GitNumstat> numstatByPath = parseGitNumstat(numstatResult.stdout());

        List<GitChangeEntry> result = new ArrayList<>();
        for (TrackedChange trackedChange : trackedChanges) {
            GitNumstat stat = numstatByPath.get(trackedChange.path());
            int added = stat == null ? 0 : stat.added();
            int removed = stat == null ? 0 : stat.removed();
            boolean binary = stat != null && stat.binary();
            String workspacePath = workspacePathFor(run, repository, trackedChange.path());
            result.add(new GitChangeEntry(
                    repository.alias(), trackedChange.path(), workspacePath,
                    trackedChange.status(), added, removed, binary,
                    isProduced(workspacePath, producedSet) || isProduced(trackedChange.path(), producedSet)
            ));
        }

        CommandResult untrackedResult = runGitQuery(
                run,
                repository.root(),
                List.of("git", "ls-files", "--others", "--exclude-standard")
        );
        if (untrackedResult.exitCode() != 0) {
            throw new ValidationException("Failed to read untracked git changes for run: " + run.getId());
        }
        List<String> untrackedPaths = parseUntrackedPaths(untrackedResult.stdout());
        if (excludedAgentPrefix != null) {
            untrackedPaths = untrackedPaths.stream()
                    .filter((path) -> !isAgentWorkspacePath(path, excludedAgentPrefix))
                    .toList();
        }
        for (String path : untrackedPaths) {
            if (result.stream().anyMatch((entry) -> path.equals(entry.path()))) {
                continue;
            }
            GitNumstat stat = readUntrackedNumstat(run, repository, path);
            int added = stat == null ? 0 : stat.added();
            int removed = stat == null ? 0 : stat.removed();
            boolean binary = stat != null && stat.binary();
            String workspacePath = workspacePathFor(run, repository, path);
            result.add(new GitChangeEntry(
                    repository.alias(), path, workspacePath, "untracked", added, removed, binary,
                    isProduced(workspacePath, producedSet) || isProduced(path, producedSet)));
        }

        return result;
    }

    private List<GitChangeEntry> listRangeChanges(
            RunEntity run,
            RunRepositoryWorkspace repository,
            String baseRevision,
            String headRevision,
            Set<String> producedSet
    ) {
        String revisionRange = baseRevision + ".." + headRevision;
        CommandResult trackedResult = runGitQuery(
                run,
                repository.root(),
                List.of("git", "diff", "--name-status", "--find-renames", revisionRange, "--")
        );
        if (trackedResult.exitCode() != 0) {
            throw new ValidationException("Failed to read range git changes for run: " + run.getId());
        }
        List<TrackedChange> trackedChanges = parseTrackedChanges(trackedResult.stdout());
        CommandResult numstatResult = runGitQuery(
                run,
                repository.root(),
                List.of("git", "diff", "--numstat", "--find-renames", revisionRange, "--")
        );
        if (numstatResult.exitCode() != 0) {
            throw new ValidationException("Failed to read range git numstat for run: " + run.getId());
        }
        Map<String, GitNumstat> numstatByPath = parseGitNumstat(numstatResult.stdout());

        List<GitChangeEntry> result = new ArrayList<>();
        for (TrackedChange trackedChange : trackedChanges) {
            GitNumstat stat = numstatByPath.get(trackedChange.path());
            int added = stat == null ? 0 : stat.added();
            int removed = stat == null ? 0 : stat.removed();
            boolean binary = stat != null && stat.binary();
            String workspacePath = workspacePathFor(run, repository, trackedChange.path());
            result.add(new GitChangeEntry(
                    repository.alias(), trackedChange.path(), workspacePath,
                    trackedChange.status(), added, removed, binary,
                    isProduced(workspacePath, producedSet) || isProduced(trackedChange.path(), producedSet)
            ));
        }
        return result;
    }

    private String workspacePathFor(RunEntity run, RunRepositoryWorkspace repository, String repoRelativePath) {
        Path runRoot = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        if (repository.root().equals(runRoot)) {
            return repoRelativePath;
        }
        return repository.alias() + "/" + repoRelativePath;
    }

    public boolean isUntrackedPath(RunEntity run, String path) {
        return isUntrackedPath(run, defaultRepositoryWorkspace(run), path);
    }

    public boolean isUntrackedPath(RunEntity run, RunRepositoryWorkspace repository, String path) {
        CommandResult result = runGitQuery(
                run,
                repository.root(),
                List.of("git", "ls-files", "--others", "--exclude-standard", "--", path)
        );
        if (result.exitCode() != 0) {
            return false;
        }
        return parseUntrackedPaths(result.stdout()).contains(path);
    }

    /**
     * Workspace-relative paths hidden by {@code .gitignore} (or other standard git exclude
     * mechanisms — {@code .git/info/exclude}, global excludes), as a single batched query per tree
     * build (avoids calling git once per file). Directory entries are returned with a trailing
     * {@code /} (git's {@code --directory} flag collapses an entirely-ignored directory into one
     * entry instead of listing every file inside it), so callers should match a child directory by
     * {@code name + "/"} and a child file by its exact path.
     *
     * <p>Used to hide git-ignored paths from the run code tree ({@link RunCodeViewService}) instead
     * of hardcoding {@code .hgsdlc} — see
     * {@code docs/superpowers/specs/2026-07-05-hgsdlc-visibility-produced-artifacts-design.md}.
     */
    public Set<String> listGitIgnoredPaths(RunEntity run) {
        return listGitIgnoredPaths(run, defaultRepositoryWorkspace(run));
    }

    public Set<String> listGitIgnoredPaths(RunEntity run, RunRepositoryWorkspace repository) {
        CommandResult result = runGitQuery(
                run,
                repository.root(),
                List.of("git", "ls-files", "--others", "--ignored", "--exclude-standard", "--directory")
        );
        if (result.exitCode() != 0) {
            return Set.of();
        }
        return new java.util.LinkedHashSet<>(parseUntrackedPaths(result.stdout()));
    }

    /**
     * Directory name of the current coding agent's private workspace (e.g. {@code .gigacode}),
     * or {@code null} when no agent is configured. Used to hide agent scaffolding from views.
     */
    public String excludedAgentDir(RunEntity run) {
        String prefix = resolveExcludedAgentPrefix(run);
        if (prefix == null) {
            return null;
        }
        return prefix.endsWith("/") ? prefix.substring(0, prefix.length() - 1) : prefix;
    }

    private String resolveExcludedAgentPrefix(RunEntity run) {
        if (run == null) {
            return null;
        }
        String flowSnapshotJson = TextUtil.trimToNull(run.getFlowSnapshotJson());
        if (flowSnapshotJson == null) {
            return null;
        }
        try {
            FlowModel flowModel = objectMapper.readValue(flowSnapshotJson, FlowModel.class);
            String codingAgent = TextUtil.normalize(TextUtil.trimToNull(flowModel.getCodingAgent()));
            if (codingAgent == null || !codingAgent.matches("[a-z0-9_-]+")) {
                return null;
            }
            return "." + codingAgent + "/";
        } catch (JsonProcessingException ex) {
            return null;
        }
    }

    private boolean isAgentWorkspacePath(String path, String excludedAgentPrefix) {
        String normalizedPath = path == null ? "" : path.replace('\\', '/');
        if (normalizedPath.startsWith(excludedAgentPrefix)) {
            return true;
        }
        String prefixWithoutTrailingSlash = excludedAgentPrefix.endsWith("/")
                ? excludedAgentPrefix.substring(0, excludedAgentPrefix.length() - 1)
                : excludedAgentPrefix;
        return normalizedPath.equals(prefixWithoutTrailingSlash);
    }

    private GitNumstat readUntrackedNumstat(RunEntity run, RunRepositoryWorkspace repository, String path) {
        CommandResult result = runGitQuery(run, repository.root(), List.of(
                "git", "diff", "--numstat", "--no-index", "--", "/dev/null", path
        ));
        if (result.exitCode() != 0 && result.exitCode() != 1) {
            return null;
        }
        Map<String, GitNumstat> parsed = parseGitNumstat(result.stdout());
        if (parsed.containsKey(path)) {
            return parsed.get(path);
        }
        if (!parsed.isEmpty()) {
            return parsed.values().iterator().next();
        }
        return null;
    }

    private CommandResult runGitQuery(RunEntity run, List<String> command) {
        return runGitQuery(run, resolveProjectRoot(run), command);
    }

    private CommandResult runGitQuery(RunEntity run, Path workingDirectory, List<String> command) {
        Path operationRoot = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                .resolve(".runtime")
                .resolve("gate-review");
        String suffix = String.valueOf(System.nanoTime());
        Path stdoutPath = operationRoot.resolve("git-" + suffix + ".stdout.log");
        Path stderrPath = operationRoot.resolve("git-" + suffix + ".stderr.log");
        try {
            ProcessExecutionPort.ProcessExecutionResult result = processExecutionPort.execute(
                    new ProcessExecutionPort.ProcessExecutionRequest(
                            run.getId(),
                            command,
                            workingDirectory,
                            Math.max(10, gitOperationProperties.getTimeoutSeconds()),
                            stdoutPath,
                            stderrPath,
                            true
                    )
            );
            return new CommandResult(result.exitCode(), result.stdout(), result.stderr(), result.stdoutPath(), result.stderrPath());
        } catch (IOException ex) {
            throw new ValidationException("Failed to execute git command for run: " + run.getId());
        }
    }

    private String readRevisionFileContent(RunEntity run, RunRepositoryWorkspace repository, String revision, String path) {
        CommandResult existsResult = runGitQuery(
                run, repository.root(), List.of("git", "cat-file", "-e", revision + ":" + path));
        if (existsResult.exitCode() != 0) {
            return "";
        }
        CommandResult showResult = runGitQuery(run, repository.root(), List.of("git", "show", revision + ":" + path));
        if (showResult.exitCode() != 0) {
            throw new ValidationException("Failed to read file content for path: " + path);
        }
        return showResult.stdout() == null ? "" : showResult.stdout();
    }

    /**
     * Metadata of a blob at {@code revision:path} without exposing its raw content: existence,
     * byte size and whether it is binary (a NUL byte within the first
     * {@value #BINARY_PROBE_BYTES} bytes). Lets callers apply the same too_large/is_binary guard
     * to the diff base side that the working-tree side already gets, so deleted files or files that
     * were large/binary in the base revision never leak raw {@code original_content}.
     */
    public RevisionBlob describeRevisionBlob(RunEntity run, String revision, String path) {
        return describeRevisionBlob(run, defaultRepositoryWorkspace(run), revision, path);
    }

    public RevisionBlob describeRevisionBlob(RunEntity run, RunRepositoryWorkspace repository, String revision, String path) {
        String sanitized = sanitizePath(path);
        CommandResult existsResult = runGitQuery(
                run, repository.root(), List.of("git", "cat-file", "-e", revision + ":" + sanitized));
        if (existsResult.exitCode() != 0) {
            return new RevisionBlob(false, 0L, false);
        }
        long size = revisionBlobSize(run, repository, revision, sanitized);
        boolean binary = revisionBlobBinary(run, repository, revision, sanitized, size);
        return new RevisionBlob(true, size, binary);
    }

    private long revisionBlobSize(RunEntity run, RunRepositoryWorkspace repository, String revision, String path) {
        CommandResult result = runGitQuery(
                run, repository.root(), List.of("git", "cat-file", "-s", revision + ":" + path));
        if (result.exitCode() != 0) {
            return 0L;
        }
        String raw = TextUtil.trimToNull(result.stdout());
        if (raw == null) {
            return 0L;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException ex) {
            return 0L;
        }
    }

    private boolean revisionBlobBinary(RunEntity run, RunRepositoryWorkspace repository, String revision, String path, long size) {
        if (size <= 0) {
            return false;
        }
        CommandResult result = runGitQuery(run, repository.root(), List.of("git", "show", revision + ":" + path));
        if (result.exitCode() != 0 || result.stdoutPath() == null) {
            return false;
        }
        int probe = (int) Math.min(size, BINARY_PROBE_BYTES);
        try {
            WorkspacePort.ReadChunkResult chunk = workspacePort.readChunk(Path.of(result.stdoutPath()), 0, probe);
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

    /** Size/binary metadata for a blob at a specific revision, without its content. */
    public record RevisionBlob(boolean exists, long size, boolean binary) {}

    private String readCurrentFileContent(RunEntity run, RunRepositoryWorkspace repository, String path) {
        Path projectRoot = repository.root();
        Path resolved = projectRoot.resolve(path).normalize();
        if (!resolved.startsWith(projectRoot) || !workspacePort.exists(resolved) || workspacePort.isDirectory(resolved)) {
            return "";
        }
        try {
            if (isHtmlPath(path)) {
                var file = workspacePort.readFileSecurely(runWorkspacePaths.resolveRunWorkspaceRoot(run),
                        resolved, MAX_FILE_PREVIEW_BYTES);
                if (file.size() > MAX_FILE_PREVIEW_BYTES) {
                    throw new ValidationException("HTML file is too large for review: " + path);
                }
                return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(file.content())).toString();
            }
            return workspacePort.readString(resolved, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new ValidationException("Failed to read current file content for path: " + path);
        }
    }

    static boolean isHtmlPath(String path) {
        String lowerPath = path.toLowerCase(Locale.ROOT);
        return lowerPath.endsWith(".html") || lowerPath.endsWith(".htm");
    }

    public String sanitizePath(String path) {
        String value = TextUtil.trimToNull(path);
        if (value == null) {
            throw new ValidationException("path is required");
        }
        if (Path.of(value).isAbsolute()) {
            throw new ValidationException("absolute path is forbidden");
        }
        Path normalized = Path.of(value).normalize();
        if (normalized.startsWith("..")) {
            throw new ValidationException("path escapes repository root");
        }
        return normalized.toString().replace('\\', '/');
    }

    private List<TrackedChange> parseTrackedChanges(String rawStatus) {
        if (rawStatus == null || rawStatus.isBlank()) {
            return List.of();
        }
        List<TrackedChange> changes = new ArrayList<>();
        for (String line : rawStatus.split("\n")) {
            String value = TextUtil.trimToNull(line);
            if (value == null) {
                continue;
            }
            String[] parts = value.split("\t");
            if (parts.length < 2) {
                continue;
            }
            String statusCode = parts[0].trim();
            String path;
            if (statusCode.startsWith("R") && parts.length >= 3) {
                path = parts[2].trim();
            } else {
                path = parts[1].trim();
            }
            if (path.isBlank()) {
                continue;
            }
            changes.add(new TrackedChange(path.replace('\\', '/'), mapTrackedStatus(statusCode)));
        }
        return changes;
    }

    private String mapTrackedStatus(String statusCode) {
        if (statusCode == null || statusCode.isBlank()) {
            return "modified";
        }
        String normalized = statusCode.toUpperCase(java.util.Locale.ROOT);
        if (normalized.startsWith("R")) {
            return "renamed";
        }
        if (normalized.startsWith("A")) {
            return "added";
        }
        if (normalized.startsWith("D")) {
            return "deleted";
        }
        if (normalized.startsWith("M")) {
            return "modified";
        }
        return normalized.toLowerCase(java.util.Locale.ROOT);
    }

    private List<String> parseUntrackedPaths(String rawPaths) {
        if (rawPaths == null || rawPaths.isBlank()) {
            return List.of();
        }
        return Arrays.stream(rawPaths.split("\n"))
                .map(TextUtil::trimToNull)
                .filter(Objects::nonNull)
                .map((value) -> value.replace('\\', '/'))
                .distinct()
                .toList();
    }

    private Map<String, GitNumstat> parseGitNumstat(String rawNumstat) {
        Map<String, GitNumstat> stats = new LinkedHashMap<>();
        if (rawNumstat == null || rawNumstat.isBlank()) {
            return stats;
        }
        for (String line : rawNumstat.split("\n")) {
            if (line == null || line.isBlank()) {
                continue;
            }
            String[] parts = line.split("\t");
            if (parts.length < 3) {
                continue;
            }
            String addedRaw = parts[0].trim();
            String removedRaw = parts[1].trim();
            String path = normalizeNumstatPath(parts[2].trim());
            boolean binary = "-".equals(addedRaw) || "-".equals(removedRaw);
            int added = binary ? 0 : parseIntSafe(addedRaw);
            int removed = binary ? 0 : parseIntSafe(removedRaw);
            stats.put(path, new GitNumstat(added, removed, binary));
        }
        return stats;
    }

    private String normalizeNumstatPath(String rawPath) {
        String path = rawPath == null ? "" : rawPath.trim();
        if (path.contains(" => ")) {
            String[] parts = path.split(" => ");
            path = parts[parts.length - 1].trim();
        }
        if (path.startsWith("b/")) {
            path = path.substring(2);
        }
        return path;
    }

    private int parseIntSafe(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private Path resolveProjectRoot(RunEntity run) {
        return runWorkspacePaths.resolveProjectRoot(run);
    }

    private RunRepositoryWorkspace defaultRepositoryWorkspace(RunEntity run) {
        return new RunRepositoryWorkspace(
                run.getId(),
                RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG,
                resolveProjectRoot(run),
                null,
                run.getTargetBranch(),
                run.getWorkBranch(),
                null
        );
    }

    private record GitNumstat(int added, int removed, boolean binary) {}

    private record TrackedChange(String path, String status) {}
}
