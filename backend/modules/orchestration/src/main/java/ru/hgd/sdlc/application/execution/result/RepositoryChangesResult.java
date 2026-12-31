package ru.hgd.sdlc.application.execution.result;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public record RepositoryChangesResult(
        String alias,
        List<GitChangeEntry> changes,
        int filesChanged,
        int addedLines,
        int removedLines,
        String reviewBaseHeadSha,
        String reviewHeadSha,
        boolean workingTree
) {
    public RepositoryChangesResult(String alias, List<GitChangeEntry> changes, int filesChanged,
                                   int addedLines, int removedLines) {
        this(alias, changes, filesChanged, addedLines, removedLines, null, null, true);
    }

    public RepositoryChangesResult withComparison(String base, String head, boolean working) {
        return new RepositoryChangesResult(alias, changes, filesChanged, addedLines, removedLines, base, head, working);
    }

    public RepositoryChangesResult withChanges(List<GitChangeEntry> entries) {
        return from(alias, entries).withComparison(reviewBaseHeadSha, reviewHeadSha, workingTree);
    }

    public static RepositoryChangesResult from(String alias, List<GitChangeEntry> changes) {
        List<GitChangeEntry> safeChanges = changes == null ? List.of() : changes;
        return new RepositoryChangesResult(
                alias,
                safeChanges,
                safeChanges.size(),
                safeChanges.stream().mapToInt(GitChangeEntry::added).sum(),
                safeChanges.stream().mapToInt(GitChangeEntry::removed).sum()
        );
    }

    public static List<RepositoryChangesResult> groupByRepository(List<GitChangeEntry> changes) {
        List<GitChangeEntry> safeChanges = changes == null ? List.of() : changes;
        Map<String, List<GitChangeEntry>> grouped = safeChanges.stream()
                .collect(Collectors.groupingBy(
                        change -> change.repoAlias() == null || change.repoAlias().isBlank() ? "main" : change.repoAlias(),
                        java.util.LinkedHashMap::new,
                        Collectors.toList()
                ));
        return grouped.entrySet().stream()
                .map(entry -> from(entry.getKey(), entry.getValue()))
                .toList();
    }
}
