package ru.hgd.sdlc.application.execution.support;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.util.LogicalPathUtil;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.nio.file.Path;
import java.util.List;

@Component
public class ProjectWorkspacePathResolver {

    private final RunWorkspacePaths paths;
    private final RunRepositoryWorkspaceService runRepositoryWorkspaceService;

    @Autowired
    public ProjectWorkspacePathResolver(
            RunWorkspacePaths paths,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService
    ) {
        this.paths = paths;
        this.runRepositoryWorkspaceService = runRepositoryWorkspaceService;
    }

    public ProjectWorkspacePathResolver(RunWorkspacePaths paths) {
        this(paths, null);
    }

    public ProjectWorkspacePathResolution resolveProjectPath(RunEntity run, String rawPath) {
        return resolve(run, rawPath, false);
    }

    public ProjectWorkspacePathResolution resolveProjectGlob(RunEntity run, String rawPath) {
        return resolve(run, rawPath, true);
    }

    private ProjectWorkspacePathResolution resolve(RunEntity run, String rawPath, boolean glob) {
        String normalizedInput = normalizeInput(rawPath);
        ProjectWorkspacePathResolution multirepoResolution =
                resolveMultirepoSnapshotPath(run, normalizedInput, rawPath, glob);
        if (multirepoResolution != null) {
            return multirepoResolution;
        }
        List<RunRepositoryWorkspace> repositories = runRepositoryWorkspaceService == null
                ? List.of()
                : runRepositoryWorkspaceService.repositoriesForRun(run);
        if (repositories.size() > 1) {
            int slash = normalizedInput.indexOf('/');
            if (slash > 0) {
                throw violation("Project path repository alias is not selected: " + normalizedInput.substring(0, slash));
            }
            throw violation("Project path must include repository alias: " + rawPath);
        }
        if (repositories.size() == 1) {
            RunRepositoryWorkspace repository = repositories.getFirst();
            String aliasPrefix = repository.alias() + "/";
            boolean explicitSelectedAlias = normalizedInput.equals(repository.alias())
                    || normalizedInput.startsWith(aliasPrefix);
            String repoRelativeRaw = explicitSelectedAlias
                    ? (normalizedInput.equals(repository.alias()) ? "" : normalizedInput.substring(aliasPrefix.length()))
                    : normalizedInput;
            String repoRelative = normalizeRelativePath(repoRelativeRaw, rawPath);
            if (repoRelative.isBlank()) {
                throw violation("Project path must point inside repository " + repository.alias() + ": " + rawPath);
            }
            Path absolute = glob ? repository.root() : repository.root().resolve(repoRelative).normalize();
            if (!absolute.startsWith(repository.root())) {
                throw violation("Path escapes repository root: " + rawPath);
            }
            return new ProjectWorkspacePathResolution(
                    rawPath,
                    repository.alias() + "/" + repoRelative,
                    repository.alias(),
                    repository.root(),
                    repoRelative,
                    absolute,
                    explicitSelectedAlias,
                    glob
            );
        }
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
        Path absolute = glob ? repoRoot : repoRoot.resolve(repoRelative).normalize();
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

    private ProjectWorkspacePathResolution resolveMultirepoSnapshotPath(
            RunEntity run,
            String normalizedInput,
            String originalPath,
            boolean glob
    ) {
        if (runRepositoryWorkspaceService == null) {
            return null;
        }
        List<RunRepositoryWorkspace> repositories = runRepositoryWorkspaceService.repositoriesForRun(run);
        if (repositories.size() <= 1) {
            return null;
        }
        int slash = normalizedInput.indexOf('/');
        if (slash <= 0) {
            return null;
        }
        String alias = normalizedInput.substring(0, slash);
        RunRepositoryWorkspace repository = repositories.stream()
                .filter(candidate -> candidate.alias().equals(alias))
                .findFirst()
                .orElse(null);
        if (repository == null) {
            return null;
        }
        String repoRelative = normalizeRelativePath(normalizedInput.substring(slash + 1), originalPath);
        if (repoRelative.isBlank()) {
            throw violation("Project path must point inside repository " + alias + ": " + originalPath);
        }
        Path repoRoot = repository.root();
        Path absolute = glob ? repoRoot : repoRoot.resolve(repoRelative).normalize();
        if (!absolute.startsWith(repoRoot)) {
            throw violation("Path escapes repository root: " + originalPath);
        }
        return new ProjectWorkspacePathResolution(
                originalPath,
                alias + "/" + repoRelative,
                alias,
                repoRoot,
                repoRelative,
                absolute,
                true,
                glob
        );
    }

    private String normalizeInput(String rawPath) {
        String value = TextUtil.trimToNull(rawPath);
        if (value == null) {
            throw violation("Path is required");
        }
        String slashNormalized = value.replace('\\', '/');
        if (LogicalPathUtil.isAbsolutePathLike(slashNormalized)) {
            throw violation("Absolute path is forbidden: " + value);
        }
        while (slashNormalized.startsWith("./")) {
            slashNormalized = slashNormalized.substring(2);
        }
        return slashNormalized;
    }

    private String normalizeRelativePath(String value, String originalPath) {
        if (LogicalPathUtil.escapesRelativeRoot(value)) {
            throw violation("Path escapes repository root: " + originalPath);
        }
        return LogicalPathUtil.normalizeRelative(value);
    }

    private RunStepService.NodeFailureException violation(String message) {
        return new RunStepService.NodeFailureException("PATH_POLICY_VIOLATION", message, false);
    }
}
