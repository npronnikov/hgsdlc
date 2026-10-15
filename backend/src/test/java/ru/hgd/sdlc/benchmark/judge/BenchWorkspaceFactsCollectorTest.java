package ru.hgd.sdlc.benchmark.judge;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.benchmark.eval.BenchWorkspaceFactsCollector.WorkspaceFacts;
import ru.hgd.sdlc.application.benchmark.eval.BenchWorkspaceFactsCollector;
import ru.hgd.sdlc.application.execution.result.GitChangeEntry;
import ru.hgd.sdlc.application.execution.service.RunGitReviewCore;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Кап числа untracked-патчей (по git diff --no-index на файл) и отметка усечения в фактах. */
class BenchWorkspaceFactsCollectorTest {

    private final RunGitReviewCore runGitReviewCore = Mockito.mock(RunGitReviewCore.class);
    private final ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
    private final RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);

    private BenchWorkspaceFactsCollector collector;
    private RunEntity run;

    @BeforeEach
    void setUp() throws Exception {
        collector = new BenchWorkspaceFactsCollector(runGitReviewCore, processExecutionPort, runWorkspacePaths);
        run = new RunEntity();
        run.setId(java.util.UUID.fromString("22222222-2222-2222-2222-222222222222"));
        run.setStatus(RunStatus.COMPLETED);
        run.setBaseHeadSha("0123456789abcdef0123456789abcdef01234567");
        Mockito.when(runGitReviewCore.excludedAgentPaths(run)).thenReturn(java.util.List.of());
        Mockito.when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(Path.of("/ws/runs/r1"));
        Mockito.when(runWorkspacePaths.resolveRunScopeRoot(Mockito.any())).thenReturn(Path.of("/ws/runs/r1"));
        Mockito.when(runWorkspacePaths.resolveProjectRoot(run)).thenReturn(Path.of("/ws/runs/r1/main"));
        Mockito.when(processExecutionPort.execute(Mockito.any())).thenAnswer(invocation -> {
            ProcessExecutionPort.ProcessExecutionRequest request = invocation.getArgument(0);
            boolean untrackedPatch = request.command().contains("--no-index");
            return new ProcessExecutionPort.ProcessExecutionResult(
                    untrackedPatch ? 1 : 0, untrackedPatch ? "patch\n" : "tracked\n", "", null, null);
        });
    }

    @Test
    void untrackedBeyondCapStopsSpawningProcesses() throws Exception {
        Mockito.when(runGitReviewCore.listChanges(Mockito.eq(run), Mockito.any()))
                .thenReturn(untrackedChanges(BenchWorkspaceFactsCollector.MAX_UNTRACKED_PATCHES + 50));

        WorkspaceFacts facts = collector.collect(run);

        // tracked-дифф + кап untracked-патчей, остальные 50 файлов не порождают процессов
        Mockito.verify(processExecutionPort, Mockito.times(
                        1 + BenchWorkspaceFactsCollector.MAX_UNTRACKED_PATCHES))
                .execute(Mockito.any());
        Assertions.assertTrue(facts.untrackedTruncated());
        Assertions.assertTrue(facts.projectionJson().contains("\"untracked_truncated\":true"),
                facts.projectionJson());
    }

    @Test
    void untrackedWithinCapPatchesAll() throws Exception {
        List<GitChangeEntry> changes = new ArrayList<>();
        changes.add(new GitChangeEntry("Main.java", "modified", 3, 1, false, false));
        changes.add(new GitChangeEntry("New.java", "untracked", 5, 0, false, false));
        Mockito.when(runGitReviewCore.listChanges(Mockito.eq(run), Mockito.any()))
                .thenReturn(changes);

        WorkspaceFacts facts = collector.collect(run);

        Mockito.verify(processExecutionPort, Mockito.times(2)).execute(Mockito.any());
        Assertions.assertFalse(facts.untrackedTruncated());
        Assertions.assertTrue(facts.diff().contains("tracked"));
        Assertions.assertTrue(facts.diff().contains("patch"));
        Assertions.assertEquals(2, facts.filesChanged());
    }

    @Test
    void clearedRunSkipsGitCollection() throws Exception {
        run.setClearedAt(java.time.Instant.parse("2026-09-12T10:00:00Z"));

        WorkspaceFacts facts = collector.collect(run);

        Mockito.verify(processExecutionPort, Mockito.never()).execute(Mockito.any());
        Assertions.assertTrue(facts.workspaceCleared());
        Assertions.assertEquals("", facts.diff());
    }

    private static List<GitChangeEntry> untrackedChanges(int count) {
        List<GitChangeEntry> changes = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            changes.add(new GitChangeEntry("f" + index + ".txt", "untracked", 1, 0, false, false));
        }
        return changes;
    }
}
