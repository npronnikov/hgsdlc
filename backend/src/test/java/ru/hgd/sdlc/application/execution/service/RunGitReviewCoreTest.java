package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.settings.AgentTemplateLoaderTestSupport;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.result.GitChangeEntry;
import ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.settings.AgentTemplateLoader;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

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
        return newCore(processExecutionPort, producedArtifactPaths,
                AgentTemplateLoaderTestSupport.fromApplicationConfig());
    }

    private RunGitReviewCore newCore(ProcessExecutionPort processExecutionPort,
            ProducedArtifactPaths producedArtifactPaths, AgentTemplateLoader agents) {
        SettingsService settingsService = Mockito.mock(SettingsService.class);
        Mockito.when(settingsService.getAiTimeoutSeconds()).thenReturn(30);
        WorkspaceFs workspaceFs = Mockito.mock(WorkspaceFs.class);
        WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
        Mockito.when(workspacePort.isDirectory(Mockito.any())).thenReturn(false);
        ObjectMapper objectMapper = new ObjectMapper();
        return new RunGitReviewCore(
                settingsService,
                new RunWorkspacePaths(settingsService, workspaceFs),
                processExecutionPort,
                workspacePort,
                objectMapper,
                producedArtifactPaths,
                agents
        );
    }

    @Test
    void workspacePrivatePathDoesNotHideSameRelativePathInRepository() throws Exception {
        var processes = Mockito.mock(ProcessExecutionPort.class);
        Mockito.when(processes.execute(Mockito.any())).thenAnswer(call -> {
            ProcessExecutionPort.ProcessExecutionRequest request = call.getArgument(0);
            String output = request.command().contains("--name-status") ? "M\ttools/settings.json\n"
                    : request.command().contains("--numstat") ? "1\t0\ttools/settings.json\n" : "";
            return new ProcessExecutionPort.ProcessExecutionResult(0, output, "", "out", "err");
        });
        var produced = Mockito.mock(ProducedArtifactPaths.class);
        var agents = AgentTemplateLoaderTestSupport.fromApplicationConfig(Map.of(
                "runtime.agent-descriptors.qwen.settings-path", "tools/settings.json"));
        var core = newCore(processes, produced, agents);
        var run = newRun();
        run.setFlowSnapshotJson("{\"coding_agent\":\"qwen\"}");
        java.nio.file.Path root = java.nio.file.Path.of(run.getWorkspaceRoot());
        var repository = new ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace(
                run.getId(), "main", root.resolve("main"), "https://example.com/main.git", "main", "work", null);
        assertThat(core.listChanges(run, repository, new RunGitReviewCore.WorkingTreeBase("HEAD")))
                .extracting(GitChangeEntry::path).containsExactly("tools/settings.json");
        var legacyRepository = new ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace(
                run.getId(), "main", root, "https://example.com/main.git", "main", "work", null);
        assertThat(core.listChanges(run, legacyRepository, new RunGitReviewCore.WorkingTreeBase("HEAD"))).isEmpty();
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
}
