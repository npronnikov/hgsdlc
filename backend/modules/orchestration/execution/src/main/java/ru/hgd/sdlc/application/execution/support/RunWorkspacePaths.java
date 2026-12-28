package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.project.RepositoryAlias;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import ru.hgd.sdlc.application.execution.exception.NodeFailureException;

import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

@Component
public class RunWorkspacePaths {

    public static final String PRIMARY_REPOSITORY_SLUG = RepositoryAlias.PRIMARY;
    public static final Map<String, String> AGENT_STORAGE = Map.of(
            "qwen", ".qwen/runtime",
            "gigacode", ".gigacode/runtime",
            "claude", ".claude-profile",
            "codex", ".codex-home");

    private final WorkspaceRootProvider workspaceRootProvider;
    private final WorkspaceFs workspaceFs;

    public RunWorkspacePaths(WorkspaceRootProvider workspaceRootProvider, WorkspaceFs workspaceFs) {
        this.workspaceRootProvider = workspaceRootProvider;
        this.workspaceFs = workspaceFs;
    }

    public Path resolveRunWorkspaceRoot(String workspaceRoot, UUID runId) {
        return RunWorkspaceRoot.resolve(workspaceRoot, runId);
    }

    public Path resolveRunWorkspaceRoot(RunEntity run) {
        return resolveRunRoot(run.getWorkspaceRoot(), run.getId());
    }

    public Path resolveRunRoot(String storedWorkspaceRoot, UUID runId) {
        return RunWorkspaceRoot.resolveRunRoot(storedWorkspaceRoot, runId, workspaceRootProvider);
    }

    public Path resolveProjectScopeRoot(Path runWorkspaceRoot) {
        Path runRoot = runWorkspaceRoot.toAbsolutePath().normalize();
        return runRoot.resolve(PRIMARY_REPOSITORY_SLUG);
    }

    public Path resolveRunScopeRoot(Path runWorkspaceRoot) {
        return runWorkspaceRoot.resolve(".hgsdlc").toAbsolutePath().normalize();
    }

    public Path resolveProjectRoot(RunEntity run) {
        return resolveProjectScopeRoot(resolveRunWorkspaceRoot(run));
    }

    public Path resolvePrimaryRepositoryRoot(RunEntity run) {
        return resolveRunWorkspaceRoot(run).resolve(PRIMARY_REPOSITORY_SLUG).toAbsolutePath().normalize();
    }

    public Path resolveAgentWorkingDirectory(RunEntity run) {
        return resolveRunWorkspaceRoot(run);
    }

    public Path resolveRuntimeLogsRoot(RunEntity run) {
        Path path = resolveRunScopeRoot(resolveRunWorkspaceRoot(run)).resolve("logs");
        workspaceFs.createDirectories(path);
        return path;
    }

    public Path resolveNodeExecutionRoot(RunEntity run, NodeExecutionEntity execution) {
        Path path = nodeExecutionRoot(run, execution);
        workspaceFs.createDirectories(path);
        return path;
    }

    public Path nodeExecutionRoot(RunEntity run, NodeExecutionEntity execution) {
        return resolveRunScopeRoot(resolveRunWorkspaceRoot(run))
                .resolve("nodes")
                .resolve(execution.getNodeId())
                .resolve("attempt-" + execution.getAttemptNo());
    }

    public Path resolvePath(RunEntity run, String scopeRaw, String value) {
        if (value == null || value.isBlank()) {
            throw new NodeFailureException("PATH_POLICY_VIOLATION", "Path is required", false);
        }
        if (Path.of(value).isAbsolute()) {
            throw new NodeFailureException("PATH_POLICY_VIOLATION", "Absolute path is forbidden: " + value, false);
        }
        Path runWorkspaceRoot = resolveRunWorkspaceRoot(run);
        Path root = "project".equals(defaultScope(scopeRaw))
                ? resolveProjectScopeRoot(runWorkspaceRoot)
                : resolveRunScopeRoot(runWorkspaceRoot);
        Path resolved = root.resolve(value).normalize();
        if (!resolved.startsWith(root)) {
            throw new NodeFailureException("PATH_POLICY_VIOLATION", "Path escapes root: " + value, false);
        }
        return resolved;
    }

    public boolean isGlobPattern(String path) {
        return path.contains("*");
    }

    public Path resolveGlobBase(RunEntity run, NodeExecutionEntity execution, String scopeRaw) {
        if ("project".equals(defaultScope(scopeRaw))) {
            return resolveProjectRoot(run);
        }
        return resolveNodeExecutionRoot(run, execution);
    }

    private String defaultScope(String scopeRaw) {
        String normalized = TextUtil.normalize(scopeRaw);
        return "project".equals(normalized) ? "project" : "run";
    }
}
