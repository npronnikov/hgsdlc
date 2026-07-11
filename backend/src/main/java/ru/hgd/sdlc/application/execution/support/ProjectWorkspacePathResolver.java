package ru.hgd.sdlc.application.execution.support;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.nio.file.Path;

@Component
public class ProjectWorkspacePathResolver {

    private final RunWorkspacePaths paths;

    public ProjectWorkspacePathResolver(RunWorkspacePaths paths) {
        this.paths = paths;
    }

    public ProjectWorkspacePathResolution resolveProjectPath(RunEntity run, String rawPath) {
        return resolve(run, rawPath, false);
    }

    public ProjectWorkspacePathResolution resolveProjectGlob(RunEntity run, String rawPath) {
        return resolve(run, rawPath, true);
    }

    private ProjectWorkspacePathResolution resolve(RunEntity run, String rawPath, boolean glob) {
        String normalizedInput = normalizeInput(rawPath);
        boolean explicitMain = normalizedInput.equals(RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG)
                || normalizedInput.startsWith(RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG + "/");
        String repoRelativeRaw = explicitMain
                ? (normalizedInput.equals(RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG)
                ? ""
                : normalizedInput.substring((RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG + "/").length()))
                : normalizedInput;
        String repoRelative = normalizeRelativePath(repoRelativeRaw, rawPath);
        if (repoRelative.isBlank()) {
            throw violation("Project path must point inside primary repository: " + rawPath);
        }
        Path repoRoot = paths.resolveProjectRoot(run);
        Path absolute = repoRoot.resolve(repoRelative).normalize();
        if (!absolute.startsWith(repoRoot)) {
            throw violation("Path escapes repository root: " + rawPath);
        }
        return new ProjectWorkspacePathResolution(
                rawPath,
                RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG + "/" + repoRelative,
                RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG,
                repoRoot,
                repoRelative,
                absolute,
                explicitMain,
                glob
        );
    }

    private String normalizeInput(String rawPath) {
        String value = TextUtil.trimToNull(rawPath);
        if (value == null) {
            throw violation("Path is required");
        }
        String slashNormalized = value.replace('\\', '/');
        if (Path.of(slashNormalized).isAbsolute()) {
            throw violation("Absolute path is forbidden: " + value);
        }
        while (slashNormalized.startsWith("./")) {
            slashNormalized = slashNormalized.substring(2);
        }
        return slashNormalized;
    }

    private String normalizeRelativePath(String value, String originalPath) {
        String normalized = Path.of(value).normalize().toString().replace('\\', '/');
        if (normalized.equals("..") || normalized.startsWith("../")) {
            throw violation("Path escapes repository root: " + originalPath);
        }
        return normalized;
    }

    private RunStepService.NodeFailureException violation(String message) {
        return new RunStepService.NodeFailureException("PATH_POLICY_VIOLATION", message, false);
    }
}
