package ru.hgd.sdlc.application.benchmark.eval;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.result.GitChangeEntry;
import ru.hgd.sdlc.application.execution.service.RunGitReviewCore;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Eager-сбор фактов воркспейса ДО tx (git-сбор не держит соединение): unified diff
 * base_sha..working-tree + untracked-патчи (≤256KB хранения), numstat-статистика.
 * Проекция для судьи/кэша без timing/token-полей — иначе ключ уникален у каждой клетки.
 */
@Component
public class BenchWorkspaceFactsCollector {

    public static final int MAX_DIFF_BYTES = 256 * 1024;
    public static final int MAX_UNTRACKED_PATCHES = 200;
    private static final int GIT_TIMEOUT_SECONDS = 300;

    private final RunGitReviewCore runGitReviewCore;
    private final ProcessExecutionPort processExecutionPort;
    private final RunWorkspacePaths runWorkspacePaths;

    public BenchWorkspaceFactsCollector(
            RunGitReviewCore runGitReviewCore,
            ProcessExecutionPort processExecutionPort,
            RunWorkspacePaths runWorkspacePaths
    ) {
        this.runGitReviewCore = runGitReviewCore;
        this.processExecutionPort = processExecutionPort;
        this.runWorkspacePaths = runWorkspacePaths;
    }

    public WorkspaceFacts collect(RunEntity run) {
        if (run.getClearedAt() != null) {
            return WorkspaceFacts.cleared(
                    run.getStatus() == null ? null : run.getStatus().name().toLowerCase(Locale.ROOT),
                    run.getErrorCode(),
                    TextUtil.trimToNull(run.getBaseHeadSha()));
        }
        String baseSha = TextUtil.trimToNull(run.getBaseHeadSha());
        String ref = baseSha != null ? baseSha : "HEAD";
        List<GitChangeEntry> changes = runGitReviewCore.listChanges(run, new RunGitReviewCore.WorkingTreeBase(ref));
        String fullDiff = buildDiff(run, ref, changes);
        boolean truncated = fullDiff.getBytes(StandardCharsets.UTF_8).length > MAX_DIFF_BYTES;
        String storedDiff = truncated ? truncateUtf8(fullDiff) : fullDiff;
        // untracked сверх капа не патчатся (по git diff --no-index на файл): иначе патологический
        // кандидат монополизирует поток финализатора десятками тысяч процессов
        boolean untrackedTruncated = changes.stream()
                .filter(change -> "untracked".equals(change.status()))
                .count() > MAX_UNTRACKED_PATCHES;
        long added = 0;
        long removed = 0;
        for (GitChangeEntry change : changes) {
            added += change.added();
            removed += change.removed();
        }
        return new WorkspaceFacts(
                false,
                run.getStatus() == null ? null : run.getStatus().name().toLowerCase(Locale.ROOT),
                run.getErrorCode(),
                baseSha,
                storedDiff,
                ChecksumUtil.sha256(fullDiff),
                truncated,
                untrackedTruncated,
                changes.size(),
                added,
                removed);
    }

    public record WorkspaceFacts(
            boolean workspaceCleared,
            String runStatus,
            String runErrorCode,
            String baseSha,
            String diff,
            String diffChecksum,
            boolean diffTruncated,
            boolean untrackedTruncated,
            int filesChanged,
            long linesAdded,
            long linesRemoved
    ) {
        public static WorkspaceFacts cleared(String runStatus, String runErrorCode, String baseSha) {
            return new WorkspaceFacts(true, runStatus, runErrorCode, baseSha, "", "", false, false, 0, 0, 0);
        }

        /**
         * Стабильная проекция для кэш-ключа и facts.json судьи: без timing/token-полей.
         * run_status размежевывает завершённый и упавший на полудиффе ран (run_not_finalized)
         * и не даёт кэшу выдать вердикт завершённого запуска незавершённому.
         */
        public String projectionJson() {
            return "{\"workspace_cleared\":" + workspaceCleared
                    + ",\"run_status\":" + jsonString(runStatus)
                    + ",\"run_error_code\":" + jsonString(runErrorCode)
                    + ",\"files_changed\":" + filesChanged
                    + ",\"lines_added\":" + linesAdded
                    + ",\"lines_removed\":" + linesRemoved
                    + ",\"diff_truncated\":" + diffTruncated
                    + ",\"untracked_truncated\":" + untrackedTruncated + "}";
        }

        private static String jsonString(String value) {
            return value == null ? "null" : "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
        }
    }

    private String buildDiff(RunEntity run, String ref, List<GitChangeEntry> changes) {
        StringBuilder diff = new StringBuilder();
        ProcessExecutionPort.ProcessExecutionResult tracked = runGit(run, trackedDiffCommand(run, ref));
        if (tracked.exitCode() != 0) {
            throw new ValidationException("Failed to read git diff for run: " + run.getId());
        }
        appendFragment(diff, tracked.stdout());
        int untrackedPatched = 0;
        for (GitChangeEntry change : changes) {
            if (!"untracked".equals(change.status())) {
                continue;
            }
            if (++untrackedPatched > MAX_UNTRACKED_PATCHES) {
                break;
            }
            ProcessExecutionPort.ProcessExecutionResult patch = runGit(run, List.of(
                    "git", "diff", "--no-index", "--", "/dev/null", change.path()));
            // exit 1 = файлы отличаются (норма для --no-index)
            if (patch.exitCode() == 0 || patch.exitCode() == 1) {
                appendFragment(diff, patch.stdout());
            }
        }
        return diff.toString();
    }

    private List<String> trackedDiffCommand(RunEntity run, String ref) {
        List<String> command = new ArrayList<>(List.of("git", "diff", "--find-renames", ref, "--", "."));
        for (String path : runGitReviewCore.excludedAgentPaths(run, runWorkspacePaths.resolveProjectRoot(run))) {
            command.add(":(top,exclude)" + path);
            command.add(":(top,exclude)" + path + "/**");
        }
        return command;
    }

    private ProcessExecutionPort.ProcessExecutionResult runGit(RunEntity run, List<String> command) {
        Path operationRoot = runWorkspacePaths
                .resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                .resolve(".runtime")
                .resolve("bench-facts");
        String suffix = String.valueOf(System.nanoTime());
        try {
            return processExecutionPort.execute(new ProcessExecutionPort.ProcessExecutionRequest(
                    run.getId(),
                    command,
                    runWorkspacePaths.resolveProjectRoot(run),
                    GIT_TIMEOUT_SECONDS,
                    operationRoot.resolve("git-" + suffix + ".stdout.log"),
                    operationRoot.resolve("git-" + suffix + ".stderr.log"),
                    false,
                    // запас на маркер: сохраняем всё равно не больше MAX_DIFF_BYTES
                    MAX_DIFF_BYTES + 1024L));
        } catch (java.io.IOException ex) {
            throw new ValidationException("Failed to read git diff for run: " + run.getId());
        }
    }

    private static void appendFragment(StringBuilder diff, String fragment) {
        if (fragment == null || fragment.isEmpty()) {
            return;
        }
        // дальше капа фрагменты не копим: сохранённый дифф всё равно урезан до MAX_DIFF_BYTES
        if (diff.length() >= MAX_DIFF_BYTES) {
            return;
        }
        if (diff.length() > 0 && diff.charAt(diff.length() - 1) != '\n') {
            diff.append('\n');
        }
        diff.append(fragment);
    }

    private static String truncateUtf8(String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        String cut = new String(bytes, 0, MAX_DIFF_BYTES, StandardCharsets.UTF_8);
        return cut + "\n[truncated: diff is larger than " + MAX_DIFF_BYTES + " bytes]";
    }
}
