package ru.hgd.sdlc.application.execution.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.GitChangeEntry;
import ru.hgd.sdlc.application.execution.result.RunCodeChangesResult;
import ru.hgd.sdlc.application.execution.result.RunCodeTreeResult;
import ru.hgd.sdlc.application.execution.result.RunCodeTreeResult.RunCodeTreeNode;
import ru.hgd.sdlc.application.execution.result.RunFileContentResult;
import ru.hgd.sdlc.application.execution.result.RunFileDiffResult;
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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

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
    private static final Set<String> ALWAYS_HIDDEN = Set.of(".git", ".hgsdlc");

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

    public RunCodeViewService(
            ExecutionRunRepository runRepository,
            RunWorkspacePaths runWorkspacePaths,
            WorkspacePort workspacePort,
            RunGitReviewCore gitReviewCore
    ) {
        this.runRepository = runRepository;
        this.runWorkspacePaths = runWorkspacePaths;
        this.workspacePort = workspacePort;
        this.gitReviewCore = gitReviewCore;
    }

    @Transactional(readOnly = true)
    public RunCodeChangesResult listChanges(UUID runId) {
        RunEntity run = getRun(runId);
        DiffBaseSelection selection = resolveDiffBase(run);
        if (!isWorkspaceReady(run)) {
            return new RunCodeChangesResult(runId, selection.label(), false, List.of(), 0, 0, 0, false);
        }
        List<GitChangeEntry> all = gitReviewCore.listChanges(run, selection.base());
        boolean truncated = all.size() > MAX_CHANGES;
        List<GitChangeEntry> changes = truncated ? all.subList(0, MAX_CHANGES) : all;
        int added = changes.stream().mapToInt(GitChangeEntry::added).sum();
        int removed = changes.stream().mapToInt(GitChangeEntry::removed).sum();
        return new RunCodeChangesResult(
                runId, selection.label(), true, changes, changes.size(), added, removed, truncated
        );
    }

    @Transactional(readOnly = true)
    public RunCodeTreeResult listTree(UUID runId, String dirPath) {
        RunEntity run = getRun(runId);
        String relativeDir = sanitizeDirectory(dirPath);
        Path projectRoot = runWorkspacePaths.resolveProjectRoot(run);
        if (!isWorkspaceReady(run)) {
            return new RunCodeTreeResult(false, relativeDir, List.of());
        }
        Path targetDir = projectRoot.resolve(relativeDir).normalize();
        if (!targetDir.startsWith(projectRoot)) {
            throw new ValidationException("path escapes repository root");
        }
        if (!workspacePort.exists(targetDir) || !workspacePort.isDirectory(targetDir)) {
            throw new NotFoundException("Directory not found: " + relativeDir);
        }

        Map<String, GitChangeEntry> changeByPath = new java.util.HashMap<>();
        for (GitChangeEntry change : gitReviewCore.listChanges(run, resolveDiffBase(run).base())) {
            changeByPath.put(change.path(), change);
        }
        String agentDir = gitReviewCore.excludedAgentDir(run);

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
            String relPath = projectRoot.relativize(child).toString().replace('\\', '/');
            boolean directory = workspacePort.isDirectory(child);
            if (directory) {
                nodes.add(new RunCodeTreeNode(name, relPath, "dir", true, null, null, null));
                continue;
            }
            Long size = safeSize(child);
            Boolean binary = size == null ? null : isBinary(child, size);
            GitChangeEntry change = changeByPath.get(relPath);
            nodes.add(new RunCodeTreeNode(
                    name, relPath, "file", false, size, binary, change == null ? null : change.status()
            ));
        }
        nodes.sort(
                Comparator.comparing((RunCodeTreeNode n) -> "dir".equals(n.kind()) ? 0 : 1)
                        .thenComparing(n -> n.name().toLowerCase(Locale.ROOT))
        );
        return new RunCodeTreeResult(true, relativeDir, nodes);
    }

    @Transactional(readOnly = true)
    public RunFileDiffResult buildFileDiff(UUID runId, String path) {
        RunEntity run = getRun(runId);
        DiffBaseSelection selection = resolveDiffBase(run);
        String sanitized = gitReviewCore.sanitizePath(path);
        Path projectRoot = runWorkspacePaths.resolveProjectRoot(run);
        Path resolved = projectRoot.resolve(sanitized).normalize();

        if (workspacePort.exists(resolved) && !workspacePort.isDirectory(resolved)) {
            Long size = safeSize(resolved);
            if (size != null && size > MAX_CONTENT_BYTES) {
                return new RunFileDiffResult(runId, sanitized, selection.label(), "", "", "", false, true);
            }
            if (size != null && isBinary(resolved, size)) {
                return new RunFileDiffResult(runId, sanitized, selection.label(), "", "", "", true, false);
            }
        }

        RunGitReviewCore.FileDiff diff = gitReviewCore.buildFileDiff(run, selection.base(), sanitized);
        return new RunFileDiffResult(
                runId, diff.path(), selection.label(),
                diff.patch(), diff.originalContent(), diff.modifiedContent(), false, false
        );
    }

    @Transactional(readOnly = true)
    public RunFileContentResult readFile(UUID runId, String path) {
        RunEntity run = getRun(runId);
        String sanitized = gitReviewCore.sanitizePath(path);
        Path projectRoot = runWorkspacePaths.resolveProjectRoot(run);
        Path resolved = projectRoot.resolve(sanitized).normalize();
        if (!resolved.startsWith(projectRoot)) {
            throw new ValidationException("path escapes repository root");
        }
        if (!workspacePort.exists(resolved) || workspacePort.isDirectory(resolved)) {
            throw new NotFoundException("File not found: " + sanitized);
        }
        long size = safeSize(resolved) == null ? 0L : safeSize(resolved);
        String language = languageFor(sanitized);
        if (size > MAX_CONTENT_BYTES) {
            return new RunFileContentResult(runId, sanitized, null, size, false, true, language);
        }
        if (isBinary(resolved, size)) {
            return new RunFileContentResult(runId, sanitized, null, size, true, false, language);
        }
        try {
            String content = workspacePort.readString(resolved, StandardCharsets.UTF_8);
            return new RunFileContentResult(runId, sanitized, content, size, false, false, language);
        } catch (IOException ex) {
            throw new ValidationException("Failed to read file content for path: " + sanitized);
        }
    }

    private DiffBaseSelection resolveDiffBase(RunEntity run) {
        String baseSha = TextUtil.trimToNull(run.getBaseHeadSha());
        if (baseSha != null) {
            return new DiffBaseSelection(new RunGitReviewCore.WorkingTreeBase(baseSha), "run_base");
        }
        return new DiffBaseSelection(new RunGitReviewCore.WorkingTreeBase("HEAD"), "head");
    }

    private boolean isWorkspaceReady(RunEntity run) {
        Path projectRoot = runWorkspacePaths.resolveProjectRoot(run);
        return workspacePort.exists(projectRoot) && workspacePort.exists(projectRoot.resolve(".git"));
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
}
