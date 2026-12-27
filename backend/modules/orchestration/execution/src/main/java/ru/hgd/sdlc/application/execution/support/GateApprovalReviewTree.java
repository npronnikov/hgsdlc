package ru.hgd.sdlc.application.execution.support;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;
import ru.hgd.sdlc.application.execution.command.OwnedGateApprovalCommand;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Freezes the review tree using a separate Git index, leaving the checkout's index intact. */
@Component
@RequiredArgsConstructor
public class GateApprovalReviewTree {
    public static final String REVIEW_HEAD_SHAS = OwnedGateApprovalCommand.REVIEW_HEAD_SHAS;
    public static final String REVIEW_TREE_SHAS = OwnedGateApprovalCommand.REVIEW_TREE_SHAS;

    private final RunGitCommandRunner gitCommandRunner;
    private final RunWorkspacePaths runWorkspacePaths;
    private final GitOperationProperties gitOperationProperties;
    private final RunRepositoryWorkspaceService runRepositoryWorkspaceService;

    public Map<String, String> captureReviewTreeShas(RunEntity run, Map<String, String> reviewHeads) {
        var trees = new LinkedHashMap<String, String>();
        for (var repository : runRepositoryWorkspaceService.repositoriesForRun(run)) {
            String head = reviewHeads.get(repository.alias());
            if (head == null) {
                throw new ConflictException("The review HEAD is missing for " + repository.alias());
            }
            trees.put(repository.alias(), readWorktreeSha(run, repository.root(), head));
        }
        return trees;
    }

    String readWorktreeSha(RunEntity run, Path root, String head) {
        try {
            Path temporary = runWorkspacePaths.createGitScratch(run, "hgsdlc-gate-review-");
            try {
                var environment = Map.of("GIT_INDEX_FILE", temporary.resolve("review.index").toString());
                ensureSuccess("git read-tree", runGitWithEnvironment(run, List.of("git", "read-tree", head),
                        root, temporary, "review_read_tree", environment));
                ensureSuccess("git add -A", runGitWithEnvironment(run, gitAddAllCommand(run, root),
                        root, temporary, "review_add", environment));
                var tree = runGitWithEnvironment(run, List.of("git", "write-tree"), root, temporary,
                        "review_write_tree", environment);
                ensureSuccess("git write-tree", tree);
                return firstLine(tree.stdout());
            } finally {
                FileSystemUtils.deleteRecursively(temporary);
            }
        } catch (IOException ex) {
            throw new ValidationException("Could not capture the approval tree");
        }
    }

    static String firstLine(String value) {
        String normalized = TextUtil.trimToNull(value);
        return normalized == null ? null : normalized.split("\\R", 2)[0].trim();
    }

    List<String> gitAddAllCommand(RunEntity run, Path workingDirectory) {
        if (workingDirectory.equals(runWorkspacePaths.resolveRunWorkspaceRoot(run))) {
            return List.of("git", "add", "-A", "--", ".", ":(top,exclude).hgsdlc/**");
        }
        return List.of("git", "add", "-A", "--", ".");
    }

    CommandResult runGitWithEnvironment(
            RunEntity run,
            List<String> command,
            Path workingDirectory,
            Path operationRoot,
            String operationName,
            Map<String, String> environment
    ) {
        Path stdoutPath = operationRoot.resolve(operationName + ".stdout.log");
        Path stderrPath = operationRoot.resolve(operationName + ".stderr.log");
        try {
            return gitCommandRunner.runWorkspaceGitCommand(run.getId(), command, workingDirectory,
                    runWorkspacePaths.resolveRunWorkspaceRoot(run), environment,
                    gitOperationProperties.getTimeoutSeconds(), stdoutPath, stderrPath);
        } catch (IOException ex) {
            throw new ValidationException("Approve git command failed: " + operationName);
        }
    }

    static void ensureSuccess(String operation, CommandResult result) {
        if (result.exitCode() == 0) {
            return;
        }
        String errorMessage = TextUtil.trimToNull(result.stderr());
        if (errorMessage == null) {
            errorMessage = TextUtil.trimToNull(result.stdout());
        }
        throw new ValidationException(
                operation + " failed: "
                        + TextUtil.truncate(errorMessage, 1000)
        );
    }
}
