package ru.hgd.sdlc.application.execution.result;

import java.util.List;
import java.util.UUID;

/**
 * Run-level list of changed files relative to the diff base.
 *
 * @param diffBase "run_base" when changes are computed against the run base SHA, "head" on fallback
 * @param truncated true when the change set exceeded the listing cap and was truncated
 */
public record RunCodeChangesResult(
        UUID runId,
        String diffBase,
        boolean workspaceReady,
        List<GitChangeEntry> changes,
        List<RepositoryChangesResult> repositories,
        int filesChanged,
        int added,
        int removed,
        boolean truncated
) {
    public RunCodeChangesResult(
            UUID runId,
            String diffBase,
            boolean workspaceReady,
            List<GitChangeEntry> changes,
            int filesChanged,
            int added,
            int removed,
            boolean truncated
    ) {
        this(
                runId,
                diffBase,
                workspaceReady,
                changes,
                RepositoryChangesResult.groupByRepository(changes),
                filesChanged,
                added,
                removed,
                truncated
        );
    }
}
