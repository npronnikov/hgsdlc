package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.GitChangeEntry;
import ru.hgd.sdlc.application.execution.result.RepositoryChangesResult;
import ru.hgd.sdlc.application.execution.result.RunCodeChangesResult;
import ru.hgd.sdlc.application.execution.result.RunCodeTreeResult;
import ru.hgd.sdlc.application.execution.result.RunCodeTreeResult.RunCodeTreeNode;
import ru.hgd.sdlc.application.execution.result.RunFileContentResult;
import ru.hgd.sdlc.application.execution.result.RunFileDiffResult;
import ru.hgd.sdlc.application.execution.result.RunRawFileResult;
import ru.hgd.sdlc.application.execution.support.ContentHashing;
import ru.hgd.sdlc.application.execution.support.ProjectWorkspacePathResolution;
import ru.hgd.sdlc.application.execution.support.ProjectWorkspacePathResolver;
import ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * Run-level, read-only code viewing: lazy workspace tree, changed-file list, per-file diff and
 * file content. Diff base is the run base SHA when available, falling back to HEAD.
 *
 * <p>Shares all git mechanics with the human gate review via {@link RunGitReviewCore}; this service
 * adds run-scoped base resolution, directory traversal, and size/binary guards.
 */
@Service
public class RunCodeViewService {

    static final long MAX_CONTENT_BYTES = 1_000_000L;
    static final int MAX_CHANGES = 2000;
    private static final int BINARY_PROBE_BYTES = 8000;
    private static final Set<String> ALWAYS_HIDDEN = Set.of(".git");

    private static final Map<String, String> LANGUAGE_BY_EXTENSION = Map.ofEntries(
            Map.entry("java", "java"), Map.entry("kt", "kotlin"), Map.entry("js", "javascript"),
            Map.entry("jsx", "javascript"), Map.entry("ts", "typescript"), Map.entry("tsx", "typescript"),
            Map.entry("py", "python"), Map.entry("rb", "ruby"), Map.entry("go", "go"),
            Map.entry("rs", "rust"), Map.entry("json", "json"), Map.entry("yaml", "yaml"),
            Map.entry("yml", "yaml"), Map.entry("xml", "xml"), Map.entry("html", "html"),
            Map.entry("css", "css"), Map.entry("scss", "scss"), Map.entry("md", "markdown"),
            Map.entry("sql", "sql"), Map.entry("sh", "shell"), Map.entry("properties", "properties"),
            Map.entry("gradle", "groovy"), Map.entry("groovy", "groovy"), Map.entry("c", "c"),
            Map.entry("h", "c"), Map.entry("cpp", "cpp"), Map.entry("hpp", "cpp"),
            Map.entry("cs", "csharp"), Map.entry("php", "php")
    );

    private final ExecutionRunRepository runRepository;
    private final RunWorkspacePaths runWorkspacePaths;
    private final WorkspacePort workspacePort;
    private final RunGitReviewCore gitReviewCore;
    private final ObjectMapper objectMapper;
    private final ProducedArtifactPaths producedArtifactPaths;
    private final RunRepositoryWorkspaceService runRepositoryWorkspaceService;
    private final ProjectWorkspacePathResolver projectWorkspacePathResolver;

    @Autowired
    public RunCodeViewService(
            ExecutionRunRepository runRepository,
            RunWorkspacePaths runWorkspacePaths,
            WorkspacePort workspacePort,
            RunGitReviewCore gitReviewCore,
            ObjectMapper objectMapper,
            ProducedArtifactPaths producedArtifactPaths,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService,
            ProjectWorkspacePathResolver projectWorkspacePathResolver
    ) {
        this.runRepository = runRepository;
        this.runWorkspacePaths = runWorkspacePaths;
        this.workspacePort = workspacePort;
        this.gitReviewCore = gitReviewCore;
        this.objectMapper = objectMapper;
        this.producedArtifactPaths = producedArtifactPaths;
        this.runRepositoryWorkspaceService = runRepositoryWorkspaceService;
        this.projectWorkspacePathResolver = projectWorkspacePathResolver;
    }

    public RunCodeViewService(
            ExecutionRunRepository runRepository,
            RunWorkspacePaths runWorkspacePaths,
            WorkspacePort workspacePort,
            RunGitReviewCore gitReviewCore,
            ObjectMapper objectMapper,
            ProducedArtifactPaths producedArtifactPaths
    ) {
        this(
                runRepository,
                runWorkspacePaths,
                workspacePort,
                gitReviewCore,
                objectMapper,
                producedArtifactPaths,
                null,
                new ProjectWorkspacePathResolver(runWorkspacePaths)
        );
    }

    public RunCodeViewService(
            ExecutionRunRepository runRepository,
            RunWorkspacePaths runWorkspacePaths,
            WorkspacePort workspacePort,
            RunGitReviewCore gitReviewCore,
            ObjectMapper objectMapper,
            ProducedArtifactPaths producedArtifactPaths,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService
    ) {
        this(
                runRepository,
                runWorkspacePaths,
                workspacePort,
                gitReviewCore,
                objectMapper,
                producedArtifactPaths,
                runRepositoryWorkspaceService,
                new ProjectWorkspacePathResolver(runWorkspacePaths, runRepositoryWorkspaceService)
        );
    }

    @Transactional(readOnly = true)
    public RunCodeChangesResult listChanges(UUID runId) {
        RunEntity run = getRun(runId);
        DiffBaseSelection selection = resolveDiffBase(run);
        if (!isWorkspaceReady(run)) {
            return new RunCodeChangesResult(runId, selection.label(), false, List.of(), 0, 0, 0, false);
        }
        List<RepositoryChangesResult> allRepositories = collectRepositoryChanges(
                run,
                repository -> resolveDiffBase(run, repository).base()
        );
        List<GitChangeEntry> all = allRepositories.stream()
                .flatMap(repository -> repository.changes().stream())
                .toList();
        Set<String> managed = runtimeManagedPaths(run);
        if (!managed.isEmpty()) {
            all = all.stream()
                    .filter((c) -> !isRuntimeManaged(c.path(), managed) && !isRuntimeManaged(c.workspacePath(), managed))
                    .toList();
        }
        all = all.stream()
                .filter((c) -> !RunCodePathVisibility.isHidden(c.path())
                        && !RunCodePathVisibility.isHidden(c.workspacePath()))
                .toList();
        boolean truncated = all.size() > MAX_CHANGES;
        List<GitChangeEntry> changes = truncated ? all.subList(0, MAX_CHANGES) : all;
        List<RepositoryChangesResult> repositories = RepositoryChangesResult.groupByRepository(changes);
        int added = changes.stream().mapToInt(GitChangeEntry::added).sum();
        int removed = changes.stream().mapToInt(GitChangeEntry::removed).sum();
        return new RunCodeChangesResult(
                runId, selection.label(), true, changes, repositories, changes.size(), added, removed, truncated
        );
    }

    @Transactional(readOnly = true)
    public RunCodeTreeResult listTree(UUID runId, String dirPath) {
        RunEntity run = getRun(runId);
        String relativeDir = sanitizeDirectory(dirPath);
        Path projectRoot = runWorkspacePaths.resolveProjectRoot(run);
        Path treeRoot = resolveCodeTreeRoot(run, projectRoot);
        if (!isWorkspaceReady(run)) {
            return new RunCodeTreeResult(false, relativeDir, List.of());
        }
        List<RunRepositoryWorkspace> repositories = repositoriesForRun(run);
        Path targetDir = treeRoot.resolve(relativeDir).normalize();
        if (!targetDir.startsWith(treeRoot)) {
            throw new ValidationException("path escapes workspace root");
        }
        if (!workspacePort.exists(targetDir) || !workspacePort.isDirectory(targetDir)) {
            throw new NotFoundException("Directory not found: " + relativeDir);
        }
        if (RunCodePathVisibility.isHidden(relativeDir)) {
            throw new NotFoundException("Directory not found: " + relativeDir);
        }

        Map<String, GitChangeEntry> changeByPath = new java.util.HashMap<>();
        for (RepositoryChangesResult repositoryChanges : collectRepositoryChanges(
                run,
                repository -> resolveDiffBase(run, repository).base()
        )) {
            for (GitChangeEntry change : repositoryChanges.changes()) {
                changeByPath.put(change.path(), change);
                changeByPath.put(change.workspacePath(), change);
            }
        }
        String agentDir = gitReviewCore.excludedAgentDir(run);
        Set<String> managed = runtimeManagedPaths(run);
        // Single batched git-ignore query per tree build (not per file) — see
        // RunGitReviewCore#listGitIgnoredPaths.
        Map<String, Set<String>> gitIgnoredByAlias = gitIgnoredByAlias(run, repositories);
        Set<String> produced = producedArtifactPaths.declaredForRun(run);

        List<Path> children;
        try {
            children = workspacePort.listDirectChildren(targetDir);
        } catch (IOException ex) {
            throw new ValidationException("Failed to list directory: " + relativeDir);
        }

        List<RunCodeTreeNode> nodes = new ArrayList<>();
        for (Path child : children) {
            String name = child.getFileName().toString();
            if (ALWAYS_HIDDEN.contains(name) || (agentDir != null && agentDir.equals(name))) {
                continue;
            }
            String childRel = treeRoot.relativize(child).toString().replace('\\', '/');
            String projectRel = projectRelativePath(child, projectRoot);
            RepositoryWorkspacePath repositoryPath = repositoryWorkspacePath(child, repositories);
            if (RunCodePathVisibility.isHidden(childRel) || RunCodePathVisibility.isHidden(projectRel)) {
                continue;
            }
            if (projectRel != null && isRuntimeManaged(projectRel, managed)) {
                continue;
            }
            String visibilityRel = repositoryPath == null ? projectRel : repositoryPath.repositoryRelativePath();
            boolean directory = workspacePort.isDirectory(child);
            if (visibilityRel != null && isGitIgnored(
                    visibilityRel,
                    directory,
                    repositoryPath == null ? gitIgnoredByAlias.get(null) : gitIgnoredByAlias.get(repositoryPath.alias())
            )) {
                continue;
            }
            String relPath = childRel;
            if (directory) {
                if (".hgsdlc".equals(name) || (!treeRoot.equals(projectRoot) && targetDir.equals(treeRoot))) {
                    nodes.add(new RunCodeTreeNode(name, relPath, "dir", true, null, null, null, false));
                    continue;
                }
                nodes.add(collapseDirectory(child, treeRoot, projectRoot, repositories, agentDir, gitIgnoredByAlias, managed));
                continue;
            }
            Long size = safeSize(child);
            Boolean binary = size == null ? null : isBinary(child, size);
            GitChangeEntry change = changeByPath.get(relPath);
            if (change == null) {
                change = changeByPath.get(projectRel == null ? relPath : projectRel);
            }
            nodes.add(new RunCodeTreeNode(
                    name, relPath, "file", false, size, binary,
                    change == null ? null : change.status(),
                    RunGitReviewCore.isProduced(projectRel == null ? relPath : projectRel, produced)
                            || RunGitReviewCore.isProduced(relPath, produced)
            ));
        }
        nodes.sort(
                Comparator.comparing((RunCodeTreeNode n) -> "dir".equals(n.kind()) ? 0 : 1)
                        .thenComparing(n -> n.name().toLowerCase(Locale.ROOT))
        );
        return new RunCodeTreeResult(true, relativeDir, nodes);
    }

    /**
     * Whether a workspace-relative path is hidden by {@code .gitignore} (per the batched
     * {@link RunGitReviewCore#listGitIgnoredPaths} query for this tree build). Directory entries in
     * that set carry a trailing {@code /} (git's {@code --directory} collapsing), so a directory
     * child matches on {@code path + "/"} while a file child matches on the exact path.
     */
    private boolean isGitIgnored(String relPath, boolean directory, Set<String> gitIgnored) {
        if (gitIgnored == null || gitIgnored.isEmpty()) {
            return false;
        }
        return directory ? gitIgnored.contains(relPath + "/") : gitIgnored.contains(relPath);
    }

    @Transactional(readOnly = true)
    public RunFileDiffResult buildFileDiff(UUID runId, String path) {
        RunEntity run = getRun(runId);
        String sanitized = gitReviewCore.sanitizePath(path);
        if (RunCodePathVisibility.isHidden(sanitized)) {
            throw new NotFoundException("File not found: " + sanitized);
        }
        ResolvedWorkspacePath resolvedPath = resolveRunWorkspacePath(run, sanitized);
        Path resolved = resolvedPath.path();
        RepositoryPath repositoryPath = repositoryPathFromResolution(run, resolvedPath.projectResolution());
        boolean repositoryAware = runRepositoryWorkspaceService != null;
        DiffBaseSelection selection = repositoryAware && repositoryPath != null
                ? resolveDiffBase(run, repositoryPath.repository())
                : resolveDiffBase(run);

        if (workspacePort.exists(resolved) && !workspacePort.isDirectory(resolved)) {
            Long size = safeSize(resolved);
            if (size != null && size > MAX_CONTENT_BYTES) {
                return new RunFileDiffResult(runId, sanitized, selection.label(), "", "", "", false, true);
            }
            if (size != null && isBinary(resolved, size)) {
                return new RunFileDiffResult(runId, sanitized, selection.label(), "", "", "", true, false);
            }
        }
        String gitPath = repositoryPath == null ? null : repositoryPath.repoRelativePath();
        if (gitPath == null) {
            return buildWorkspaceOnlyFileDiff(runId, sanitized, selection.label(), resolved);
        }

        // Guard the base-revision (original) side too: the working-tree check above misses deleted
        // files and files that were large/binary in the base revision, letting raw original_content
        // leak past the too_large/is_binary contract otherwise.
        String baseRef = baseRefOf(selection.base());
        if (baseRef != null) {
            RunGitReviewCore.RevisionBlob baseBlob = repositoryAware
                    ? gitReviewCore.describeRevisionBlob(run, repositoryPath.repository(), baseRef, gitPath)
                    : gitReviewCore.describeRevisionBlob(run, baseRef, gitPath);
            if (baseBlob == null) {
                baseBlob = new RunGitReviewCore.RevisionBlob(false, 0L, false);
            }
            if (baseBlob.exists() && baseBlob.size() > MAX_CONTENT_BYTES) {
                return new RunFileDiffResult(runId, sanitized, selection.label(), "", "", "", false, true);
            }
            if (baseBlob.exists() && baseBlob.binary()) {
                return new RunFileDiffResult(runId, sanitized, selection.label(), "", "", "", true, false);
            }
        }

        RunGitReviewCore.FileDiff diff = repositoryAware
                ? gitReviewCore.buildFileDiff(run, repositoryPath.repository(), selection.base(), gitPath)
                : gitReviewCore.buildFileDiff(run, selection.base(), gitPath);
        return new RunFileDiffResult(
                runId, sanitized, selection.label(),
                diff.patch(), diff.originalContent(), diff.modifiedContent(), false, false
        );
    }

    @Transactional(readOnly = true)
    public RunFileContentResult readFile(UUID runId, String path) {
        RunEntity run = getRun(runId);
        String sanitized = gitReviewCore.sanitizePath(path);
        if (RunCodePathVisibility.isHidden(sanitized)) {
            throw new NotFoundException("File not found: " + sanitized);
        }
        Path resolved = resolveRunWorkspacePath(run, sanitized).path();
        if (!workspacePort.exists(resolved) || workspacePort.isDirectory(resolved)) {
            throw new NotFoundException("File not found: " + sanitized);
        }
        long size = safeSize(resolved) == null ? 0L : safeSize(resolved);
        String language = languageFor(sanitized);
        if (size > MAX_CONTENT_BYTES) {
            return new RunFileContentResult(runId, sanitized, null, size, false, true, language, null);
        }
        if (isBinary(resolved, size)) {
            return new RunFileContentResult(runId, sanitized, null, size, true, false, language, null);
        }
        try {
            String content = workspacePort.readString(resolved, StandardCharsets.UTF_8);
            return new RunFileContentResult(
                    runId, sanitized, content, size, false, false, language,
                    ContentHashing.sha256Hex(content));
        } catch (IOException ex) {
            throw new ValidationException("Failed to read file content for path: " + sanitized);
        }
    }

    private static final java.util.Map<String, String> RAW_CONTENT_TYPES = java.util.Map.ofEntries(
            java.util.Map.entry("png", "image/png"),
            java.util.Map.entry("jpg", "image/jpeg"),
            java.util.Map.entry("jpeg", "image/jpeg"),
            java.util.Map.entry("gif", "image/gif"),
            java.util.Map.entry("webp", "image/webp"),
            java.util.Map.entry("svg", "image/svg+xml")
    );

    private static String guessContentType(String path) {
        int dot = path.lastIndexOf('.');
        if (dot < 0 || dot == path.length() - 1) {
            return "application/octet-stream";
        }
        String ext = path.substring(dot + 1).toLowerCase(Locale.ROOT);
        return RAW_CONTENT_TYPES.getOrDefault(ext, "application/octet-stream");
    }

    @Transactional(readOnly = true)
    public RunRawFileResult readRawFile(UUID runId, String path) {
        RunEntity run = getRun(runId);
        String sanitized = gitReviewCore.sanitizePath(path);
        if (RunCodePathVisibility.isHidden(sanitized)) {
            throw new NotFoundException("File not found: " + sanitized);
        }
        Path resolved = resolveRunWorkspacePath(run, sanitized).path();
        if (!workspacePort.exists(resolved) || workspacePort.isDirectory(resolved)) {
            throw new NotFoundException("File not found: " + sanitized);
        }
        long size = safeSize(resolved) == null ? 0L : safeSize(resolved);
        String contentType = guessContentType(sanitized);
        if (size > MAX_CONTENT_BYTES) {
            return new RunRawFileResult(runId, sanitized, null, contentType, size, true);
        }
        try {
            byte[] content = workspacePort.readAllBytes(resolved);
            return new RunRawFileResult(runId, sanitized, content, contentType, size, false);
        } catch (IOException ex) {
            throw new ValidationException("Failed to read file content for path: " + sanitized);
        }
    }

    /**
     * IDE-style package collapsing: a directory whose only child is another directory is merged
     * into a single node (e.g. {@code ru/sber/loans4b/osiris}). Files are never hidden — collapsing
     * stops as soon as a level has anything other than exactly one sub-directory. The node's path
     * points at the deepest directory, so expanding it lists that directory's children.
     */
    private RunCodeTreeNode collapseDirectory(
            Path startDir,
            Path treeRoot,
            Path projectRoot,
            List<RunRepositoryWorkspace> repositories,
            String agentDir,
            Map<String, Set<String>> gitIgnoredByAlias,
            Set<String> managed
    ) {
        Path current = startDir;
        StringBuilder name = new StringBuilder(current.getFileName().toString());
        for (int depth = 0; depth < 64; depth++) {
            List<Path> visible = visibleChildren(
                    current,
                    treeRoot,
                    projectRoot,
                    repositories,
                    agentDir,
                    gitIgnoredByAlias,
                    managed
            );
            if (visible.size() != 1 || !workspacePort.isDirectory(visible.get(0))) {
                break;
            }
            current = visible.get(0);
            name.append('/').append(current.getFileName().toString());
        }
        String relPath = treeRoot.relativize(current).toString().replace('\\', '/');
        return new RunCodeTreeNode(name.toString(), relPath, "dir", true, null, null, null, false);
    }

    private List<Path> visibleChildren(
            Path dir,
            Path treeRoot,
            Path projectRoot,
            List<RunRepositoryWorkspace> repositories,
            String agentDir,
            Map<String, Set<String>> gitIgnoredByAlias,
            Set<String> managed
    ) {
        try {
            List<Path> result = new ArrayList<>();
            for (Path child : workspacePort.listDirectChildren(dir)) {
                String name = child.getFileName().toString();
                if (ALWAYS_HIDDEN.contains(name) || (agentDir != null && agentDir.equals(name))) {
                    continue;
                }
                String childRel = treeRoot.relativize(child).toString().replace('\\', '/');
                String projectRel = projectRelativePath(child, projectRoot);
                RepositoryWorkspacePath repositoryPath = repositoryWorkspacePath(child, repositories);
                if (RunCodePathVisibility.isHidden(childRel) || RunCodePathVisibility.isHidden(projectRel)) {
                    continue;
                }
                if (projectRel != null && isRuntimeManaged(projectRel, managed)) {
                    continue;
                }
                String visibilityRel = repositoryPath == null ? projectRel : repositoryPath.repositoryRelativePath();
                if (visibilityRel != null && isGitIgnored(
                        visibilityRel,
                        workspacePort.isDirectory(child),
                        repositoryPath == null ? gitIgnoredByAlias.get(null) : gitIgnoredByAlias.get(repositoryPath.alias())
                )) {
                    continue;
                }
                result.add(child);
            }
            return result;
        } catch (IOException ex) {
            return List.of();
        }
    }

    /**
     * Paths the agent workspace quarantine is currently managing (project files swapped out for
     * runtime-materialized agent config, e.g. {@code CLAUDE.md}, {@code .claude}, {@code AGENT.md}).
     * These are transient runtime state that the quarantine restores after the node, so the live
     * code editor hides them — otherwise the run would appear to "delete" the project's CLAUDE.md
     * and "add" the injected runtime rules. Only entries not yet RESTORED are hidden.
     */
    private Set<String> runtimeManagedPaths(RunEntity run) {
        Path manifest = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                .resolve("quarantine")
                .resolve("quarantine.json");
        if (!workspacePort.exists(manifest)) {
            return Set.of();
        }
        try {
            JsonNode root = objectMapper.readTree(workspacePort.readString(manifest, StandardCharsets.UTF_8));
            JsonNode entries = root.path("entries");
            if (!entries.isArray()) {
                return Set.of();
            }
            Set<String> managed = new HashSet<>();
            for (JsonNode entry : entries) {
                String state = entry.path("state").asText("");
                if ("RESTORED".equals(state)) {
                    continue;
                }
                String path = TextUtil.trimToNull(entry.path("path").asText(null));
                if (path != null) {
                    managed.add(path.replace('\\', '/'));
                }
            }
            return managed;
        } catch (IOException ex) {
            return Set.of();
        }
    }

    private boolean isRuntimeManaged(String path, Set<String> managed) {
        if (managed.isEmpty() || path == null) {
            return false;
        }
        if (managed.contains(path)) {
            return true;
        }
        for (String prefix : managed) {
            if (path.startsWith(prefix + "/")) {
                return true;
            }
        }
        return false;
    }

    private DiffBaseSelection resolveDiffBase(RunEntity run) {
        String baseSha = TextUtil.trimToNull(run.getBaseHeadSha());
        if (baseSha != null) {
            return new DiffBaseSelection(new RunGitReviewCore.WorkingTreeBase(baseSha), "run_base");
        }
        return new DiffBaseSelection(new RunGitReviewCore.WorkingTreeBase("HEAD"), "head");
    }

    private DiffBaseSelection resolveDiffBase(RunEntity run, RunRepositoryWorkspace repository) {
        String baseSha = TextUtil.trimToNull(repository.baseHeadSha());
        if (baseSha != null) {
            return new DiffBaseSelection(new RunGitReviewCore.WorkingTreeBase(baseSha), "run_base");
        }
        return resolveDiffBase(run);
    }

    private List<RepositoryChangesResult> collectRepositoryChanges(
            RunEntity run,
            Function<RunRepositoryWorkspace, RunGitReviewCore.DiffBase> baseResolver
    ) {
        if (runRepositoryWorkspaceService == null) {
            return List.of(RepositoryChangesResult.from(
                    RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG,
                    gitReviewCore.listChanges(run, resolveDiffBase(run).base())
            ));
        }
        return repositoriesForRun(run).stream()
                .map(repository -> RepositoryChangesResult.from(
                        repository.alias(),
                        gitReviewCore.listChanges(run, repository, baseResolver.apply(repository))
                ))
                .toList();
    }

    private List<RunRepositoryWorkspace> repositoriesForRun(RunEntity run) {
        if (runRepositoryWorkspaceService != null) {
            return runRepositoryWorkspaceService.repositoriesForRun(run);
        }
        return List.of(new RunRepositoryWorkspace(
                run.getId(),
                RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG,
                runWorkspacePaths.resolveProjectRoot(run),
                null,
                run.getTargetBranch(),
                run.getWorkBranch(),
                run.getBaseHeadSha()
        ));
    }

    private Map<String, Set<String>> gitIgnoredByAlias(RunEntity run, List<RunRepositoryWorkspace> repositories) {
        Map<String, Set<String>> ignored = new java.util.HashMap<>();
        if (runRepositoryWorkspaceService == null) {
            Set<String> legacyIgnored = gitReviewCore.listGitIgnoredPaths(run);
            ignored.put(null, legacyIgnored);
            ignored.put(RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG, legacyIgnored);
            return ignored;
        }
        for (RunRepositoryWorkspace repository : repositories) {
            ignored.put(repository.alias(), gitReviewCore.listGitIgnoredPaths(run, repository));
        }
        return ignored;
    }

    private RepositoryWorkspacePath repositoryWorkspacePath(Path path, List<RunRepositoryWorkspace> repositories) {
        Path normalized = path.toAbsolutePath().normalize();
        for (RunRepositoryWorkspace repository : repositories) {
            Path root = repository.root().toAbsolutePath().normalize();
            if (!normalized.startsWith(root)) {
                continue;
            }
            String relative = root.relativize(normalized).toString().replace('\\', '/');
            return new RepositoryWorkspacePath(repository.alias(), relative);
        }
        return null;
    }

    private boolean isWorkspaceReady(RunEntity run) {
        if (runRepositoryWorkspaceService != null) {
            return repositoriesForRun(run).stream()
                    .anyMatch(repository -> workspacePort.exists(repository.root())
                            && workspacePort.exists(repository.root().resolve(".git")));
        }
        Path projectRoot = runWorkspacePaths.resolveProjectRoot(run);
        return workspacePort.exists(projectRoot) && workspacePort.exists(projectRoot.resolve(".git"));
    }

    private Path resolveCodeTreeRoot(RunEntity run, Path projectRoot) {
        Path runRoot = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        if (workspacePort.exists(runRoot)) {
            return runRoot;
        }
        return projectRoot;
    }

    private ResolvedWorkspacePath resolveRunWorkspacePath(RunEntity run, String sanitized) {
        Path projectRoot = runWorkspacePaths.resolveProjectRoot(run);
        Path treeRoot = resolveCodeTreeRoot(run, projectRoot);
        Path workspacePath = treeRoot.resolve(sanitized).normalize();
        if (!workspacePath.startsWith(treeRoot)) {
            throw new ValidationException("path escapes workspace root");
        }
        if (workspacePort.exists(workspacePath)) {
            ProjectWorkspacePathResolution resolution = resolveProjectPathOrNull(run, sanitized, true);
            if (resolution != null && !resolution.absolutePath().toAbsolutePath().normalize()
                    .equals(workspacePath.toAbsolutePath().normalize())) {
                resolution = null;
            }
            return new ResolvedWorkspacePath(workspacePath, resolution);
        }
        ProjectWorkspacePathResolution resolution = resolveProjectPathOrNull(run, sanitized, false);
        return new ResolvedWorkspacePath(resolution.absolutePath(), resolution);
    }

    private ProjectWorkspacePathResolution resolveProjectPathOrNull(
            RunEntity run,
            String sanitized,
            boolean allowWorkspaceOnly
    ) {
        try {
            return projectWorkspacePathResolver.resolveProjectPath(run, sanitized);
        } catch (RunStepService.NodeFailureException ex) {
            if (allowWorkspaceOnly) {
                return null;
            }
            throw new ValidationException(ex.getMessage());
        }
    }

    private RepositoryPath repositoryPathFromResolution(
            RunEntity run,
            ProjectWorkspacePathResolution resolution
    ) {
        if (resolution == null) {
            return null;
        }
        RunRepositoryWorkspace repository = repositoriesForRun(run).stream()
                .filter(candidate -> candidate.alias().equals(resolution.repoSlug()))
                .findFirst()
                .orElseGet(() -> new RunRepositoryWorkspace(
                        run.getId(),
                        resolution.repoSlug(),
                        resolution.repoRoot(),
                        null,
                        run.getTargetBranch(),
                        run.getWorkBranch(),
                        run.getBaseHeadSha()
                ));
        return new RepositoryPath(repository, resolution.repoRelativePath());
    }

    private String projectRelativePath(Path path, Path projectRoot) {
        Path normalized = path.toAbsolutePath().normalize();
        Path root = projectRoot.toAbsolutePath().normalize();
        if (!normalized.startsWith(root)) {
            return null;
        }
        return root.relativize(normalized).toString().replace('\\', '/');
    }

    private RunFileDiffResult buildWorkspaceOnlyFileDiff(
            UUID runId,
            String sanitized,
            String diffBaseLabel,
            Path resolved
    ) {
        if (!workspacePort.exists(resolved) || workspacePort.isDirectory(resolved)) {
            throw new NotFoundException("File not found: " + sanitized);
        }
        long size = safeSize(resolved) == null ? 0L : safeSize(resolved);
        if (size > MAX_CONTENT_BYTES) {
            return new RunFileDiffResult(runId, sanitized, diffBaseLabel, "", "", "", false, true);
        }
        if (isBinary(resolved, size)) {
            return new RunFileDiffResult(runId, sanitized, diffBaseLabel, "", "", "", true, false);
        }
        try {
            String content = workspacePort.readString(resolved, StandardCharsets.UTF_8);
            return new RunFileDiffResult(runId, sanitized, diffBaseLabel, "", "", content, false, false);
        } catch (IOException ex) {
            throw new ValidationException("Failed to read file content for path: " + sanitized);
        }
    }

    private String sanitizeDirectory(String dirPath) {
        String value = TextUtil.trimToNull(dirPath);
        if (value == null || ".".equals(value) || "/".equals(value)) {
            return "";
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

    private String baseRefOf(RunGitReviewCore.DiffBase base) {
        if (base instanceof RunGitReviewCore.WorkingTreeBase workingTree) {
            return workingTree.ref();
        }
        if (base instanceof RunGitReviewCore.RangeBase range) {
            return range.baseRef();
        }
        return null;
    }

    private Long safeSize(Path path) {
        try {
            return workspacePort.size(path);
        } catch (IOException ex) {
            return null;
        }
    }

    private boolean isBinary(Path path, long size) {
        int probe = (int) Math.min(size, BINARY_PROBE_BYTES);
        if (probe <= 0) {
            return false;
        }
        try {
            WorkspacePort.ReadChunkResult chunk = workspacePort.readChunk(path, 0, probe);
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

    private String languageFor(String path) {
        int dot = path.lastIndexOf('.');
        int slash = path.lastIndexOf('/');
        if (dot <= slash || dot == path.length() - 1) {
            return null;
        }
        String ext = path.substring(dot + 1).toLowerCase(Locale.ROOT);
        return LANGUAGE_BY_EXTENSION.get(ext);
    }

    private RunEntity getRun(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    private record DiffBaseSelection(RunGitReviewCore.DiffBase base, String label) {}

    private record ResolvedWorkspacePath(Path path, ProjectWorkspacePathResolution projectResolution) {}

    private record RepositoryPath(RunRepositoryWorkspace repository, String repoRelativePath) {}

    private record RepositoryWorkspacePath(String alias, String repositoryRelativePath) {}
}
