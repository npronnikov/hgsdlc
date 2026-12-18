package ru.hgd.sdlc.application.execution.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.execution.result.GitChangeEntry;
import ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;

/**
 * Unit tests for {@link RunGitReviewCore#listChanges}: (a) {@code .hgsdlc} paths are no longer
 * hidden from the gate/run changes listing (display != commit-exclusion, see
 * {@code docs/superpowers/specs/2026-07-05-hgsdlc-visibility-produced-artifacts-design.md}); (b)
 * entries whose path is a declared {@code produced_artifacts} path are flagged {@code produced=true}.
 */
class RunGitReviewCoreTest {

    private RunGitReviewCore newCore(
            ProcessExecutionPort processExecutionPort,
            ProducedArtifactPaths producedArtifactPaths
    ) {
        WorkspaceRootProvider workspaceRootProvider = Mockito.mock(WorkspaceRootProvider.class);
        WorkspaceFs workspaceFs = Mockito.mock(WorkspaceFs.class);
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        Mockito.when(workspacePort.isDirectory(Mockito.any())).thenReturn(false);
        ObjectMapper objectMapper = new ObjectMapper();
        return new RunGitReviewCore(
                gitProperties(30),
                new RunWorkspacePaths(workspaceRootProvider, workspaceFs),
                processExecutionPort,
                workspacePort,
                objectMapper,
                producedArtifactPaths
        );
    }

    private RunEntity newRun() {
        UUID runId = UUID.randomUUID();
        return RunEntity.builder()
                .id(runId)
                .workspaceRoot("/tmp/runtime-review-" + runId)
                .flowSnapshotJson("{\"nodes\":[{\"id\":\"review-node\"}]}")
                .build();
    }

    @Test
    void workingTreeDiffRejectsLinksToSharedAuthAndPrivateHistory(@TempDir Path temp) throws Exception {
        var git = Mockito.mock(ProcessExecutionPort.class);
        var paths = new RunWorkspacePaths(Mockito.mock(WorkspaceRootProvider.class), Mockito.mock(WorkspaceFs.class));
        var core = new RunGitReviewCore(gitProperties(30), paths, git, new DefaultWorkspaceAdapter(),
                new ObjectMapper(), Mockito.mock(ProducedArtifactPaths.class));
        var run = newRun();
        Path root = Files.createDirectory(temp.resolve("run"));
        run.setWorkspaceRoot(root.toString());
        Path project = Files.createDirectory(paths.resolveProjectRoot(run));
        Path auth = Files.createFile(temp.resolve("auth.json"));
        Path home = Files.createDirectory(root.resolve(".codex-home"));
        Files.createSymbolicLink(home.resolve("auth.json"), auth);
        Files.createSymbolicLink(project.resolve("alias"), home.resolve("auth.json"));
        Files.createSymbolicLink(project.resolve("history"), Files.createFile(home.resolve("history.jsonl")));
        var working = new RunGitReviewCore.WorkingTreeBase("HEAD");

        for (String path : List.of("alias", "history")) {
            assertThatThrownBy(() -> core.buildFileDiff(run, working, path)).isInstanceOf(NotFoundException.class);
        }
        Mockito.verifyNoInteractions(git);

        Mockito.when(git.execute(Mockito.any())).thenReturn(
                new ProcessExecutionPort.ProcessExecutionResult(0, "from git", "", "out", "err"));
        var range = new RunGitReviewCore.RangeBase("base", "head");
        assertThat(core.buildFileDiff(run, range, "alias").modifiedContent()).isEqualTo("from git");
        assertThat(core.buildFileDiff(run, working, "deleted").modifiedContent()).isEmpty();
    }

    @Test
    void listChangesNoLongerHidesHgsdlcPaths() throws Exception {
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        ProducedArtifactPaths producedArtifactPaths = Mockito.mock(ProducedArtifactPaths.class);
        Mockito.when(producedArtifactPaths.declaredForRun(Mockito.any())).thenReturn(Set.of());

        Mockito.when(processExecutionPort.execute(Mockito.any()))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "M\tdocs/demo/diagram.mmd\n"
                                + "A\t.hgsdlc/nodes/human-input-review/attempt-1/step-summary.json\n",
                        "", "tracked.out", "tracked.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "5\t0\tdocs/demo/diagram.mmd\n"
                                + "10\t0\t.hgsdlc/nodes/human-input-review/attempt-1/step-summary.json\n",
                        "", "numstat.out", "numstat.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0, "", "", "untracked.out", "untracked.err"
                ));

        RunGitReviewCore core = newCore(processExecutionPort, producedArtifactPaths);
        RunEntity run = newRun();

        List<GitChangeEntry> changes = core.listChanges(run, new RunGitReviewCore.WorkingTreeBase("HEAD"));

        assertThat(changes).extracting(GitChangeEntry::path)
                .containsExactlyInAnyOrder(
                        "docs/demo/diagram.mmd",
                        ".hgsdlc/nodes/human-input-review/attempt-1/step-summary.json"
                );
    }

    @Test
    void listChangesFlagsProjectScopeProducedArtifact() throws Exception {
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        ProducedArtifactPaths producedArtifactPaths = Mockito.mock(ProducedArtifactPaths.class);
        Mockito.when(producedArtifactPaths.declaredForRun(Mockito.any()))
                .thenReturn(Set.of("src/demo/Sample.java"));

        Mockito.when(processExecutionPort.execute(Mockito.any()))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "M\tsrc/demo/Sample.java\nM\tREADME.md\n",
                        "", "tracked.out", "tracked.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "3\t0\tsrc/demo/Sample.java\n1\t0\tREADME.md\n",
                        "", "numstat.out", "numstat.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0, "", "", "untracked.out", "untracked.err"
                ));

        RunGitReviewCore core = newCore(processExecutionPort, producedArtifactPaths);
        RunEntity run = newRun();

        List<GitChangeEntry> changes = core.listChanges(run, new RunGitReviewCore.WorkingTreeBase("HEAD"));

        Map<String, GitChangeEntry> byPath = changes.stream()
                .collect(java.util.stream.Collectors.toMap(GitChangeEntry::path, c -> c));
        assertThat(byPath.get("src/demo/Sample.java").produced()).isTrue();
        assertThat(byPath.get("README.md").produced()).isFalse();
    }

    @Test
    void listChangesFlagsRunScopeProducedArtifactUnderAttemptDirectory() throws Exception {
        ProcessExecutionPort processExecutionPort = Mockito.mock(ProcessExecutionPort.class);
        ProducedArtifactPaths producedArtifactPaths = Mockito.mock(ProducedArtifactPaths.class);
        // Task 1's declaredForRun() returns run-scope entries WITHOUT the attempt-<n> segment:
        // ".hgsdlc/nodes/<nodeId>/<path>" — the materialized file actually lives at
        // ".hgsdlc/nodes/<nodeId>/attempt-<n>/<path>".
        Mockito.when(producedArtifactPaths.declaredForRun(Mockito.any()))
                .thenReturn(Set.of(".hgsdlc/nodes/human-input-review/step-summary.json"));

        Mockito.when(processExecutionPort.execute(Mockito.any()))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "A\t.hgsdlc/nodes/human-input-review/attempt-1/step-summary.json\n"
                                + "A\t.hgsdlc/nodes/human-input-review/attempt-1/unrelated.json\n",
                        "", "tracked.out", "tracked.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0,
                        "10\t0\t.hgsdlc/nodes/human-input-review/attempt-1/step-summary.json\n"
                                + "2\t0\t.hgsdlc/nodes/human-input-review/attempt-1/unrelated.json\n",
                        "", "numstat.out", "numstat.err"
                ))
                .thenReturn(new ProcessExecutionPort.ProcessExecutionResult(
                        0, "", "", "untracked.out", "untracked.err"
                ));

        RunGitReviewCore core = newCore(processExecutionPort, producedArtifactPaths);
        RunEntity run = newRun();

        List<GitChangeEntry> changes = core.listChanges(run, new RunGitReviewCore.WorkingTreeBase("HEAD"));

        Map<String, GitChangeEntry> byPath = changes.stream()
                .collect(java.util.stream.Collectors.toMap(GitChangeEntry::path, c -> c));
        assertThat(byPath.get(".hgsdlc/nodes/human-input-review/attempt-1/step-summary.json").produced())
                .isTrue();
        assertThat(byPath.get(".hgsdlc/nodes/human-input-review/attempt-1/unrelated.json").produced())
                .isFalse();
    }

    private static GitOperationProperties gitProperties(int timeoutSeconds) {
        GitOperationProperties properties = new GitOperationProperties();
        properties.setTimeoutSeconds(timeoutSeconds);
        return properties;
    }
}
