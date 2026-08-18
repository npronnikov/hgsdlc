package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.nio.file.Path;
import java.util.UUID;

@Component
public class RunWorkspacePaths {

    public static final String PRIMARY_REPOSITORY_SLUG = "main";

    private final SettingsService settingsService;
    private final WorkspaceFs workspaceFs;

    public RunWorkspacePaths(SettingsService settingsService, WorkspaceFs workspaceFs) {
        this.settingsService = settingsService;
        this.workspaceFs = workspaceFs;
    }

    public Path resolveRunWorkspaceRoot(String workspaceRoot, UUID runId) {
        return Path.of(workspaceRoot).resolve(runId.toString()).toAbsolutePath().normalize();
    }

    public Path resolveRunWorkspaceRoot(RunEntity run) {
        return resolveRunRoot(run.getWorkspaceRoot(), run.getId());
    }

    public Path resolveRunRoot(String storedWorkspaceRoot, UUID runId) {
        String storedRoot = TextUtil.trimToNull(storedWorkspaceRoot);
        if (storedRoot != null) {
            return Path.of(storedRoot).toAbsolutePath().normalize();
        }
        return resolveRunWorkspaceRoot(settingsService.getWorkspaceRoot(), runId);
    }

    public Path resolveProjectScopeRoot(Path runWorkspaceRoot) {
        Path runRoot = runWorkspaceRoot.toAbsolutePath().normalize();
        Path containerPrimary = runRoot.resolve(PRIMARY_REPOSITORY_SLUG).toAbsolutePath().normalize();
        if (workspaceFs.exists(containerPrimary.resolve(".git"))) {
            return containerPrimary;
        }
        if (workspaceFs.exists(runRoot.resolve(".git"))) {
            return runRoot;
        }
        return containerPrimary;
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
        Path path = resolveRunScopeRoot(resolveRunWorkspaceRoot(run))
                .resolve("nodes")
                .resolve(execution.getNodeId())
                .resolve("attempt-" + execution.getAttemptNo());
        workspaceFs.createDirectories(path);
        return path;
    }

    public Path resolvePath(RunEntity run, String scopeRaw, String value) {
        if (value == null || value.isBlank()) {
            throw new RunStepService.NodeFailureException("PATH_POLICY_VIOLATION", "Path is required", false);
        }
        if (Path.of(value).isAbsolute()) {
            throw new RunStepService.NodeFailureException("PATH_POLICY_VIOLATION", "Absolute path is forbidden: " + value, false);
        }
        Path runWorkspaceRoot = resolveRunWorkspaceRoot(run);
        Path root = "project".equals(defaultScope(scopeRaw))
                ? resolveProjectScopeRoot(runWorkspaceRoot)
                : resolveRunScopeRoot(runWorkspaceRoot);
        Path resolved = root.resolve(value).normalize();
        if (!resolved.startsWith(root)) {
            throw new RunStepService.NodeFailureException("PATH_POLICY_VIOLATION", "Path escapes root: " + value, false);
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
