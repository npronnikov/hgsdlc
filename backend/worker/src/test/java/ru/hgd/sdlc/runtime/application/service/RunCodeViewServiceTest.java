package ru.hgd.sdlc.runtime.application.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.GitChangeEntry;
import ru.hgd.sdlc.application.execution.result.RunCodeChangesResult;
import ru.hgd.sdlc.application.execution.result.RunCodeTreeResult;
import ru.hgd.sdlc.application.execution.result.RunFileContentResult;
import ru.hgd.sdlc.application.execution.result.RunFileDiffResult;
import ru.hgd.sdlc.application.execution.service.RunCodeViewService;
import ru.hgd.sdlc.application.execution.service.RunGitReviewCore;
import ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

class RunCodeViewServiceTest {

    private final ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
    private final RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
    private final WorkspacePort workspacePort = Mockito.mock(WorkspacePort.class);
    private final RunGitReviewCore core = Mockito.mock(RunGitReviewCore.class);
    private final ProducedArtifactPaths producedArtifactPaths = Mockito.mock(ProducedArtifactPaths.class);

    private final RunRepositoryWorkspaceService workspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);

    private final RunCodeViewService service = new RunCodeViewService(
            runRepository, runWorkspacePaths, workspacePort, core,
            new com.fasterxml.jackson.databind.ObjectMapper(), producedArtifactPaths, workspaceService);

    private final Path projectRoot = Path.of("/ws").toAbsolutePath();

    private RunEntity readyRun(String baseSha) {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).build();
        bindRepository(run, projectRoot, baseSha);
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        when(runWorkspacePaths.resolveProjectRoot(run)).thenReturn(projectRoot);
        when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(projectRoot);
        when(runWorkspacePaths.resolveRunScopeRoot(projectRoot)).thenReturn(projectRoot.resolve(".hgsdlc"));
        when(workspacePort.exists(projectRoot)).thenReturn(true);
        when(workspacePort.exists(projectRoot.resolve(".git"))).thenReturn(true);
        when(core.listChanges(eq(run), any(RunRepositoryWorkspace.class), any())).thenReturn(List.of());
        when(core.excludedAgentDir(run)).thenReturn(null);
        when(core.listGitIgnoredPaths(eq(run), any(RunRepositoryWorkspace.class))).thenReturn(Set.of());
        when(producedArtifactPaths.declaredForRun(run)).thenReturn(Set.of());
        return run;
    }

    private void bindRepository(RunEntity run, Path root, String baseSha) {
        var binding = new RunRepositoryWorkspace(run.getId(), "main", root, null, null, null, baseSha);
        when(workspaceService.repositoriesForRun(run)).thenReturn(List.of(binding));
    }

    /** Registers a flat (non-directory) set of files as the direct children of the project root. */
    private void withRootChildren(RunEntity run, String... names) {
        List<Path> children = new ArrayList<>();
        for (String name : names) {
            Path child = projectRoot.resolve(name);
            children.add(child);
            when(workspacePort.isDirectory(child)).thenReturn(false);
        }
        try {
            when(workspacePort.listDirectChildren(projectRoot)).thenReturn(children);
        } catch (java.io.IOException ex) {
            throw new RuntimeException(ex);
        }
    }

    @Test
    void treeShowsHgsdlcWhenNotGitIgnored() {
        RunEntity run = readyRun("base-sha");
        when(workspacePort.isDirectory(projectRoot)).thenReturn(true);
        withRootChildren(run, ".hgsdlc", "README.md");
        when(core.listGitIgnoredPaths(eq(run), any(RunRepositoryWorkspace.class))).thenReturn(Set.of());

        RunCodeTreeResult result = service.listTree(run.getId(), null);

        Map<String, RunCodeTreeResult.RunCodeTreeNode> byName = result.nodes().stream()
                .collect(java.util.stream.Collectors.toMap(RunCodeTreeResult.RunCodeTreeNode::name, n -> n));
        assertTrue(byName.containsKey(".hgsdlc"), ".hgsdlc must be visible when not gitignored");
    }

    @Test
    void treeStartsAtRunWorkspaceRootForContainerLayout() {
        Path runRoot = Path.of("/ws/run-1").toAbsolutePath();
        Path repoRoot = runRoot.resolve("main");
        Path hgsdlcRoot = runRoot.resolve(".hgsdlc");
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).build();
        bindRepository(run, repoRoot, "base-sha");
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(runRoot);
        when(runWorkspacePaths.resolveProjectRoot(run)).thenReturn(repoRoot);
        when(runWorkspacePaths.resolveRunScopeRoot(runRoot)).thenReturn(hgsdlcRoot);
        when(workspacePort.exists(runRoot)).thenReturn(true);
        when(workspacePort.exists(repoRoot)).thenReturn(true);
        when(workspacePort.exists(repoRoot.resolve(".git"))).thenReturn(true);
        when(workspacePort.isDirectory(runRoot)).thenReturn(true);
        when(workspacePort.isDirectory(repoRoot)).thenReturn(true);
        when(workspacePort.isDirectory(hgsdlcRoot)).thenReturn(true);
        when(core.listChanges(eq(run), any(RunRepositoryWorkspace.class), any())).thenReturn(List.of());
        when(core.excludedAgentDir(run)).thenReturn(null);
        when(core.listGitIgnoredPaths(eq(run), any(RunRepositoryWorkspace.class))).thenReturn(Set.of());
        when(producedArtifactPaths.declaredForRun(run)).thenReturn(Set.of());
        try {
            when(workspacePort.listDirectChildren(runRoot)).thenReturn(List.of(repoRoot, hgsdlcRoot));
        } catch (java.io.IOException ex) {
            throw new RuntimeException(ex);
        }

        RunCodeTreeResult result = service.listTree(run.getId(), null);

        Map<String, RunCodeTreeResult.RunCodeTreeNode> byName = result.nodes().stream()
                .collect(java.util.stream.Collectors.toMap(RunCodeTreeResult.RunCodeTreeNode::name, n -> n));
        assertTrue(byName.containsKey("main"), "project repository directory must be visible at workspace root");
        assertTrue(byName.containsKey(".hgsdlc"), "run artifacts directory must be visible at workspace root");
        assertEquals("main", byName.get("main").path());
        assertEquals(".hgsdlc", byName.get(".hgsdlc").path());
    }

    @Test
    void listChangesIsReadyForSingleRepositoryRunWithNonMainAlias() {
        UUID runId = UUID.randomUUID();
        Path runRoot = Path.of("/ws/run-hgsdlc").toAbsolutePath();
        Path repoRoot = runRoot.resolve("hgsdlc");
        RunEntity run = RunEntity.builder()
                .id(runId)
                .workspaceRoot(runRoot.toString())

                .build();
        RunRepositoryWorkspaceService workspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunRepositoryWorkspace repository = new RunRepositoryWorkspace(
                runId,
                "hgsdlc",
                repoRoot,
                "https://example.com/hgsdlc.git",
                "main",
                "run/test",
                "base-sha"
        );
        RunCodeViewService repositoryAwareService = new RunCodeViewService(
                runRepository,
                runWorkspacePaths,
                workspacePort,
                core,
                new com.fasterxml.jackson.databind.ObjectMapper(),
                producedArtifactPaths,
                workspaceService
        );
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        when(workspaceService.repositoriesForRun(run)).thenReturn(List.of(repository));
        when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(runRoot);
        when(runWorkspacePaths.resolveRunScopeRoot(runRoot)).thenReturn(runRoot.resolve(".hgsdlc"));
        when(workspacePort.exists(repoRoot)).thenReturn(true);
        when(workspacePort.exists(repoRoot.resolve(".git"))).thenReturn(true);
        when(core.listChanges(eq(run), eq(repository), any())).thenReturn(List.of());
        when(core.excludedAgentDir(run)).thenReturn(null);
        when(core.listGitIgnoredPaths(eq(run), any(RunRepositoryWorkspace.class))).thenReturn(Set.of());
        when(producedArtifactPaths.declaredForRun(run)).thenReturn(Set.of());

        RunCodeChangesResult result = repositoryAwareService.listChanges(runId);

        assertTrue(result.workspaceReady());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = "front-base")
    void listChangesUsesOnlyTheSelectedRepositoryBase(String frontSha) {
        UUID runId = UUID.randomUUID();
        Path runRoot = Path.of("/ws/run-multirepo-bases").toAbsolutePath();
        Path backRoot = runRoot.resolve("back");
        Path frontRoot = runRoot.resolve("front");
        RunEntity run = RunEntity.builder()
                .id(runId)
                .workspaceRoot(runRoot.toString())

                .build();
        RunRepositoryWorkspaceService workspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunRepositoryWorkspace back = new RunRepositoryWorkspace(
                runId,
                "back",
                backRoot,
                "https://example.com/back.git",
                "main",
                "run/test",
                "back-base"
        );
        RunRepositoryWorkspace front = new RunRepositoryWorkspace(
                runId,
                "front",
                frontRoot,
                "https://example.com/front.git",
                "main",
                "run/test",
                frontSha
        );
        RunCodeViewService repositoryAwareService = new RunCodeViewService(
                runRepository,
                runWorkspacePaths,
                workspacePort,
                core,
                new com.fasterxml.jackson.databind.ObjectMapper(),
                producedArtifactPaths,
                workspaceService
        );
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        when(workspaceService.repositoriesForRun(run)).thenReturn(List.of(back, front));
        when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(runRoot);
        when(runWorkspacePaths.resolveRunScopeRoot(runRoot)).thenReturn(runRoot.resolve(".hgsdlc"));
        when(workspacePort.exists(runRoot)).thenReturn(true);
        when(workspacePort.exists(backRoot)).thenReturn(true);
        when(workspacePort.exists(backRoot.resolve(".git"))).thenReturn(true);
        when(workspacePort.exists(frontRoot)).thenReturn(true);
        when(workspacePort.exists(frontRoot.resolve(".git"))).thenReturn(true);
        when(core.listChanges(eq(run), eq(back), any())).thenReturn(List.of());
        when(core.listChanges(eq(run), eq(front), any())).thenReturn(List.of());
        when(producedArtifactPaths.declaredForRun(run)).thenReturn(Set.of());

        RunCodeChangesResult result = repositoryAwareService.listChanges(runId);

        assertTrue(result.workspaceReady());
        ArgumentCaptor<RunGitReviewCore.DiffBase> backBase =
                ArgumentCaptor.forClass(RunGitReviewCore.DiffBase.class);
        ArgumentCaptor<RunGitReviewCore.DiffBase> frontBase =
                ArgumentCaptor.forClass(RunGitReviewCore.DiffBase.class);
        Mockito.verify(core).listChanges(eq(run), eq(back), backBase.capture());
        Mockito.verify(core).listChanges(eq(run), eq(front), frontBase.capture());
        RunGitReviewCore.WorkingTreeBase backWorkingBase =
                assertInstanceOf(RunGitReviewCore.WorkingTreeBase.class, backBase.getValue());
        RunGitReviewCore.WorkingTreeBase frontWorkingBase =
                assertInstanceOf(RunGitReviewCore.WorkingTreeBase.class, frontBase.getValue());
        assertEquals("back-base", backWorkingBase.ref());
        String frontRef = frontSha == null || frontSha.isEmpty() ? "HEAD" : frontSha;
        assertEquals(frontRef, frontWorkingBase.ref());
        when(core.sanitizePath("front/README.md")).thenReturn("front/README.md");
        when(core.buildFileDiff(run, front, frontWorkingBase, "README.md"))
                .thenReturn(new RunGitReviewCore.FileDiff("README.md", "patch", "before", "after"));

        assertEquals("before", repositoryAwareService.buildFileDiff(runId, "front/README.md").originalContent());
        Mockito.verify(core).describeRevisionBlob(run, front, frontRef, "README.md");
    }

    @Test
    void treeShowsRepositoryAliasesForMultiRepositoryRunWithoutResolvingMainRoot() throws Exception {
        UUID runId = UUID.randomUUID();
        Path runRoot = Path.of("/ws/run-multirepo").toAbsolutePath();
        Path missingMainRoot = runRoot.resolve("main");
        Path backRoot = runRoot.resolve("back");
        Path frontRoot = runRoot.resolve("front");
        RunEntity run = RunEntity.builder()
                .id(runId)
                .workspaceRoot(runRoot.toString())

                .build();
        RunRepositoryWorkspaceService workspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunRepositoryWorkspace back = new RunRepositoryWorkspace(
                runId,
                "back",
                backRoot,
                "https://example.com/back.git",
                "main",
                "run/test",
                "base-sha"
        );
        RunRepositoryWorkspace front = new RunRepositoryWorkspace(
                runId,
                "front",
                frontRoot,
                "https://example.com/front.git",
                "main",
                "run/test",
                "base-sha"
        );
        RunCodeViewService repositoryAwareService = new RunCodeViewService(
                runRepository,
                runWorkspacePaths,
                workspacePort,
                core,
                new com.fasterxml.jackson.databind.ObjectMapper(),
                producedArtifactPaths,
                workspaceService
        );
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        when(workspaceService.repositoriesForRun(run)).thenReturn(List.of(back, front));
        when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(runRoot);
        when(runWorkspacePaths.resolveProjectRoot(run)).thenReturn(missingMainRoot);
        when(runWorkspacePaths.resolveRunScopeRoot(runRoot)).thenReturn(runRoot.resolve(".hgsdlc"));
        when(workspacePort.exists(runRoot)).thenReturn(true);
        when(workspacePort.exists(backRoot)).thenReturn(true);
        when(workspacePort.exists(backRoot.resolve(".git"))).thenReturn(true);
        when(workspacePort.exists(frontRoot)).thenReturn(true);
        when(workspacePort.exists(frontRoot.resolve(".git"))).thenReturn(true);
        when(workspacePort.isDirectory(runRoot)).thenReturn(true);
        when(workspacePort.isDirectory(backRoot)).thenReturn(true);
        when(workspacePort.isDirectory(frontRoot)).thenReturn(true);
        when(core.listChanges(eq(run), eq(back), any())).thenReturn(List.of());
        when(core.listChanges(eq(run), eq(front), any())).thenReturn(List.of());
        when(core.excludedAgentDir(run)).thenReturn(null);
        when(producedArtifactPaths.declaredForRun(run)).thenReturn(Set.of());
        when(workspacePort.listDirectChildren(runRoot)).thenReturn(List.of(backRoot, frontRoot));

        RunCodeTreeResult result = repositoryAwareService.listTree(runId, null);

        Map<String, RunCodeTreeResult.RunCodeTreeNode> byName = result.nodes().stream()
                .collect(java.util.stream.Collectors.toMap(RunCodeTreeResult.RunCodeTreeNode::name, n -> n));
        assertTrue(result.workspaceReady());
        assertTrue(byName.containsKey("back"));
        assertTrue(byName.containsKey("front"));
        Mockito.verify(core, Mockito.never()).listChanges(eq(run), any(RunGitReviewCore.DiffBase.class));
        Mockito.verify(core, Mockito.never()).listGitIgnoredPaths(run);
    }

    @Test
    void readFileCanOpenRunScopeArtifactFromWorkspaceRoot() throws Exception {
        Path runRoot = Path.of("/ws/run-2").toAbsolutePath();
        Path repoRoot = runRoot.resolve("main");
        Path artifact = runRoot.resolve(".hgsdlc/nodes/review/attempt-1/report.md");
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder().id(runId).build();
        bindRepository(run, repoRoot, "base-sha");
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        when(runWorkspacePaths.resolveRunWorkspaceRoot(run)).thenReturn(runRoot);
        when(runWorkspacePaths.resolveProjectRoot(run)).thenReturn(repoRoot);
        when(workspacePort.exists(runRoot)).thenReturn(true);
        when(workspacePort.exists(repoRoot)).thenReturn(true);
        when(workspacePort.exists(repoRoot.resolve(".git"))).thenReturn(true);
        when(core.sanitizePath(".hgsdlc/nodes/review/attempt-1/report.md"))
                .thenReturn(".hgsdlc/nodes/review/attempt-1/report.md");
        when(workspacePort.exists(artifact)).thenReturn(true);
        when(workspacePort.isDirectory(artifact)).thenReturn(false);
        when(workspacePort.size(artifact)).thenReturn(7L);
        when(workspacePort.readChunk(eq(artifact), eq(0L), Mockito.anyInt()))
                .thenReturn(new WorkspacePort.ReadChunkResult(0, 7, "report\n".getBytes(), 7));
        when(workspacePort.readString(artifact, java.nio.charset.StandardCharsets.UTF_8)).thenReturn("report\n");

        RunFileContentResult result = service.readFile(run.getId(), ".hgsdlc/nodes/review/attempt-1/report.md");

        assertEquals("report\n", result.content());
        assertEquals(".hgsdlc/nodes/review/attempt-1/report.md", result.path());
    }

    @Test
    void treeHidesGitIgnoredPath() {
        RunEntity run = readyRun("base-sha");
        when(workspacePort.isDirectory(projectRoot)).thenReturn(true);
        withRootChildren(run, "build.log", "README.md");
        when(core.listGitIgnoredPaths(eq(run), any(RunRepositoryWorkspace.class))).thenReturn(Set.of("build.log"));

        RunCodeTreeResult result = service.listTree(run.getId(), null);

        Map<String, RunCodeTreeResult.RunCodeTreeNode> byName = result.nodes().stream()
                .collect(java.util.stream.Collectors.toMap(RunCodeTreeResult.RunCodeTreeNode::name, n -> n));
        assertFalse(byName.containsKey("build.log"), "gitignored file must be hidden from tree");
        assertTrue(byName.containsKey("README.md"));
    }

    @Test
    void hidesRunAgentStorageAndItsAliases() throws Exception {
        RunEntity run = readyRun("base-sha");
        when(workspacePort.isDirectory(projectRoot)).thenReturn(true);
        withRootChildren(run, ".claude-profile", ".codex-home", "README.md", "alias");
        when(workspacePort.realPathIfExists(projectRoot)).thenReturn(projectRoot);
        when(workspacePort.realPathIfExists(projectRoot.resolve("alias")))
                .thenReturn(projectRoot.resolve(".claude-profile/projects/session.jsonl"));
        assertEquals(List.of("README.md"), service.listTree(run.getId(), null).nodes().stream()
                .map(RunCodeTreeResult.RunCodeTreeNode::name).toList());
        org.mockito.Mockito.verify(workspacePort).realPathIfExists(projectRoot);
        for (String path : List.of(".claude-profile/projects/session.jsonl", ".codex-home/auth.json", "alias")) {
            when(core.sanitizePath(path)).thenReturn(path);
            assertThrows(NotFoundException.class, () -> service.readFile(run.getId(), path));
            assertThrows(NotFoundException.class, () -> service.readRawFile(run.getId(), path));
            assertThrows(NotFoundException.class, () -> service.buildFileDiff(run.getId(), path));
        }
        // A changed Git link is reviewable metadata even when its target is hidden.
        when(core.listChanges(eq(run), any(RunRepositoryWorkspace.class), any())).thenReturn(List.of(
                new GitChangeEntry("alias", "modified", 1, 1, false, false)));
        assertEquals(List.of("alias"), service.listChanges(run.getId()).changes().stream().map(GitChangeEntry::path).toList());
    }

    @Test
    void treeAlwaysHidesGit() {
        RunEntity run = readyRun("base-sha");
        when(workspacePort.isDirectory(projectRoot)).thenReturn(true);
        withRootChildren(run, ".git", "README.md");
        when(core.listGitIgnoredPaths(eq(run), any(RunRepositoryWorkspace.class))).thenReturn(Set.of());

        RunCodeTreeResult result = service.listTree(run.getId(), null);

        Map<String, RunCodeTreeResult.RunCodeTreeNode> byName = result.nodes().stream()
                .collect(java.util.stream.Collectors.toMap(RunCodeTreeResult.RunCodeTreeNode::name, n -> n));
        assertFalse(byName.containsKey(".git"), ".git must always be hidden");
    }

    @Test
    void treeMarksProducedArtifactNode() {
        RunEntity run = readyRun("base-sha");
        when(workspacePort.isDirectory(projectRoot)).thenReturn(true);
        withRootChildren(run, "Sample.java", "README.md");
        when(producedArtifactPaths.declaredForRun(run)).thenReturn(Set.of("Sample.java"));

        RunCodeTreeResult result = service.listTree(run.getId(), null);

        Map<String, RunCodeTreeResult.RunCodeTreeNode> byName = result.nodes().stream()
                .collect(java.util.stream.Collectors.toMap(RunCodeTreeResult.RunCodeTreeNode::name, n -> n));
        assertTrue(byName.get("Sample.java").produced(), "declared produced_artifacts path must be flagged");
        assertFalse(byName.get("README.md").produced(), "non-produced path must not be flagged");
    }

    @Test
    void treeMarksRunScopeProducedArtifactUnderAttemptDirectory() {
        RunEntity run = readyRun("base-sha");
        when(workspacePort.isDirectory(projectRoot)).thenReturn(true);
        String attemptRelPath = ".hgsdlc/nodes/review-node/attempt-1/step-summary.json";
        Path attemptDir = projectRoot.resolve(".hgsdlc/nodes/review-node/attempt-1");
        Path attemptFile = attemptDir.resolve("step-summary.json");
        try {
            when(workspacePort.listDirectChildren(projectRoot)).thenReturn(List.of(attemptDir.getParent().getParent()));
        } catch (java.io.IOException ex) {
            throw new RuntimeException(ex);
        }
        // Simplify: query listTree directly on the attempt directory instead of walking down from root.
        when(workspacePort.exists(projectRoot.resolve(".hgsdlc/nodes/review-node/attempt-1"))).thenReturn(true);
        when(workspacePort.isDirectory(attemptDir)).thenReturn(true);
        when(workspacePort.isDirectory(attemptFile)).thenReturn(false);
        try {
            when(workspacePort.listDirectChildren(attemptDir)).thenReturn(List.of(attemptFile));
        } catch (java.io.IOException ex) {
            throw new RuntimeException(ex);
        }
        // Task 1 declares run-scope entries without the attempt-<n> segment.
        when(producedArtifactPaths.declaredForRun(run))
                .thenReturn(Set.of(".hgsdlc/nodes/review-node/step-summary.json"));

        RunCodeTreeResult result = service.listTree(run.getId(), ".hgsdlc/nodes/review-node/attempt-1");

        Map<String, RunCodeTreeResult.RunCodeTreeNode> byName = result.nodes().stream()
                .collect(java.util.stream.Collectors.toMap(RunCodeTreeResult.RunCodeTreeNode::name, n -> n));
        assertTrue(byName.get("step-summary.json").produced(), "run-scope attempt-N path must match declared path");
        assertEquals(attemptRelPath, byName.get("step-summary.json").path());
    }

    @Test
    void treeHidesNoisyRunScopeDirectoriesUnderHgsdlc() {
        RunEntity run = readyRun("base-sha");
        Path hgsdlc = projectRoot.resolve(".hgsdlc");
        Path runtime = hgsdlc.resolve(".runtime");
        Path acp = hgsdlc.resolve("acp");
        Path ask = hgsdlc.resolve("ask");
        Path context = hgsdlc.resolve("context");
        Path logs = hgsdlc.resolve("logs");
        Path nodes = hgsdlc.resolve("nodes");
        Path report = hgsdlc.resolve("report.md");
        when(workspacePort.exists(hgsdlc)).thenReturn(true);
        when(workspacePort.isDirectory(hgsdlc)).thenReturn(true);
        when(workspacePort.isDirectory(runtime)).thenReturn(true);
        when(workspacePort.isDirectory(acp)).thenReturn(true);
        when(workspacePort.isDirectory(ask)).thenReturn(true);
        when(workspacePort.isDirectory(context)).thenReturn(true);
        when(workspacePort.isDirectory(logs)).thenReturn(true);
        when(workspacePort.isDirectory(nodes)).thenReturn(true);
        when(workspacePort.isDirectory(report)).thenReturn(false);
        try {
            when(workspacePort.listDirectChildren(hgsdlc)).thenReturn(List.of(runtime, acp, ask, context, logs, nodes, report));
            when(workspacePort.listDirectChildren(nodes)).thenReturn(List.of());
        } catch (java.io.IOException ex) {
            throw new RuntimeException(ex);
        }

        RunCodeTreeResult result = service.listTree(run.getId(), ".hgsdlc");

        Map<String, RunCodeTreeResult.RunCodeTreeNode> byName = result.nodes().stream()
                .collect(java.util.stream.Collectors.toMap(RunCodeTreeResult.RunCodeTreeNode::name, n -> n));
        assertFalse(byName.containsKey(".runtime"), ".hgsdlc/.runtime must be hidden");
        assertFalse(byName.containsKey("acp"), ".hgsdlc/acp must be hidden");
        assertFalse(byName.containsKey("ask"), ".hgsdlc/ask must be hidden");
        assertFalse(byName.containsKey("context"), ".hgsdlc/context must be hidden");
        assertFalse(byName.containsKey("logs"), ".hgsdlc/logs must be hidden");
        assertTrue(byName.containsKey("nodes"), ".hgsdlc/nodes remains browsable");
        assertTrue(byName.containsKey("report.md"), "non-noisy .hgsdlc file remains visible");
    }

    @Test
    void treeHidesLogsAndCheckpointDirectoriesInsideNodeArtifacts() {
        RunEntity run = readyRun("base-sha");
        Path attempt = projectRoot.resolve(".hgsdlc/nodes/review/attempt-1");
        Path log = attempt.resolve("agent.output.log");
        Path checkpoint = attempt.resolve("checkpoint-before-agent");
        Path report = attempt.resolve("report.md");
        when(workspacePort.exists(attempt)).thenReturn(true);
        when(workspacePort.isDirectory(attempt)).thenReturn(true);
        when(workspacePort.isDirectory(log)).thenReturn(false);
        when(workspacePort.isDirectory(checkpoint)).thenReturn(true);
        when(workspacePort.isDirectory(report)).thenReturn(false);
        try {
            when(workspacePort.listDirectChildren(attempt)).thenReturn(List.of(log, checkpoint, report));
        } catch (java.io.IOException ex) {
            throw new RuntimeException(ex);
        }

        RunCodeTreeResult result = service.listTree(run.getId(), ".hgsdlc/nodes/review/attempt-1");

        Map<String, RunCodeTreeResult.RunCodeTreeNode> byName = result.nodes().stream()
                .collect(java.util.stream.Collectors.toMap(RunCodeTreeResult.RunCodeTreeNode::name, n -> n));
        assertFalse(byName.containsKey("agent.output.log"), "node *.log files must be hidden");
        assertFalse(byName.containsKey("checkpoint-before-agent"), "node checkpoint-* directories must be hidden");
        assertTrue(byName.containsKey("report.md"), "node non-log artifacts remain visible");
    }

    @Test
    void readFileRejectsHiddenRunScopePaths() throws Exception {
        RunEntity run = readyRun("base-sha");
        String hiddenPath = ".hgsdlc/nodes/review/attempt-1/agent.output.log";
        Path resolved = projectRoot.resolve(hiddenPath);
        when(core.sanitizePath(hiddenPath)).thenReturn(hiddenPath);
        when(workspacePort.exists(resolved)).thenReturn(true);
        when(workspacePort.isDirectory(resolved)).thenReturn(false);
        when(workspacePort.size(resolved)).thenReturn(7L);
        when(workspacePort.readChunk(eq(resolved), eq(0L), Mockito.anyInt()))
                .thenReturn(new WorkspacePort.ReadChunkResult(0, 7, "noise\n".getBytes(), 7));
        when(workspacePort.readString(resolved, java.nio.charset.StandardCharsets.UTF_8)).thenReturn("noise\n");

        assertThrows(NotFoundException.class, () -> service.readFile(run.getId(), hiddenPath));
    }

    @Test
    void readFileRejectsUserCtxPaths() throws Exception {
        RunEntity run = readyRun("base-sha");
        String hiddenPath = ".hgsdlc/user_ctx/spec.md";
        Path resolved = projectRoot.resolve(hiddenPath);
        when(core.sanitizePath(hiddenPath)).thenReturn(hiddenPath);
        when(workspacePort.exists(resolved)).thenReturn(true);
        when(workspacePort.isDirectory(resolved)).thenReturn(false);
        when(workspacePort.size(resolved)).thenReturn(5L);
        when(workspacePort.readChunk(eq(resolved), eq(0L), Mockito.anyInt()))
                .thenReturn(new WorkspacePort.ReadChunkResult(0, 5, "spec\n".getBytes(), 5));
        when(workspacePort.readString(resolved, java.nio.charset.StandardCharsets.UTF_8)).thenReturn("spec\n");

        assertThrows(NotFoundException.class, () -> service.readFile(run.getId(), hiddenPath));
    }

    @Test
    void changesTruncatedWhenOverCap() {
        RunEntity run = readyRun("base-sha");
        List<GitChangeEntry> many = new ArrayList<>();
        for (int i = 0; i < RunCodeViewService.MAX_CHANGES + 25; i++) {
            many.add(new GitChangeEntry("file-" + i + ".txt", "modified", 1, 0, false, false));
        }
        when(core.listChanges(eq(run), any(RunRepositoryWorkspace.class), any())).thenReturn(many);

        RunCodeChangesResult result = service.listChanges(run.getId());

        assertTrue(result.truncated());
        assertEquals(RunCodeViewService.MAX_CHANGES, result.changes().size());
        assertEquals(RunCodeViewService.MAX_CHANGES, result.filesChanged());
        assertEquals("run_base", result.diffBase());
    }

    @Test
    void changesHideNoisyRunScopePaths() {
        RunEntity run = readyRun("base-sha");
        when(core.listChanges(eq(run), any(RunRepositoryWorkspace.class), any())).thenReturn(List.of(
                new GitChangeEntry(".hgsdlc/ask/gate-1/question.prompt.md",
                        "untracked", 10, 0, false, false),
                new GitChangeEntry(".hgsdlc/ask/gate-1/question.stdout.log",
                        "untracked", 3, 0, false, false),
                new GitChangeEntry(".hgsdlc/nodes/review/attempt-1/agent.output.log",
                        "untracked", 10, 0, false, false),
                new GitChangeEntry(".hgsdlc/nodes/review/attempt-1/checkpoint-before/README.md",
                        "untracked", 1, 0, false, false),
                new GitChangeEntry(".hgsdlc/nodes/review/attempt-1/report.md",
                        "untracked", 1, 0, false, false),
                new GitChangeEntry("src/App.java", "modified", 1, 0, false, false)
        ));

        RunCodeChangesResult result = service.listChanges(run.getId());

        List<String> paths = result.changes().stream().map(GitChangeEntry::path).toList();
        assertFalse(paths.contains(".hgsdlc/ask/gate-1/question.prompt.md"));
        assertFalse(paths.contains(".hgsdlc/ask/gate-1/question.stdout.log"));
        assertFalse(paths.contains(".hgsdlc/nodes/review/attempt-1/agent.output.log"));
        assertFalse(paths.contains(".hgsdlc/nodes/review/attempt-1/checkpoint-before/README.md"));
        assertTrue(paths.contains(".hgsdlc/nodes/review/attempt-1/report.md"));
        assertTrue(paths.contains("src/App.java"));
    }

    @Test
    void diffMarksTooLargeFileWithoutCallingGit() throws Exception {
        RunEntity run = readyRun("base-sha");
        when(core.sanitizePath("big.txt")).thenReturn("big.txt");
        Path resolved = projectRoot.resolve("big.txt");
        when(workspacePort.exists(resolved)).thenReturn(true);
        when(workspacePort.isDirectory(resolved)).thenReturn(false);
        when(workspacePort.size(resolved)).thenReturn(RunCodeViewService.MAX_CONTENT_BYTES + 1);

        RunFileDiffResult result = service.buildFileDiff(run.getId(), "big.txt");

        assertTrue(result.tooLarge());
        assertFalse(result.binary());
        assertEquals("", result.patch());
        Mockito.verify(core, Mockito.never()).buildFileDiff(any(), any(), any(), any());
    }

    @Test
    void diffMarksTooLargeWhenFileDeletedButBaseBlobLarge() {
        // File removed in the working tree; the working-tree guard is skipped, so the base-revision
        // blob must still be size-checked instead of leaking raw original_content.
        RunEntity run = readyRun("base-sha");
        when(core.sanitizePath("deleted-big.txt")).thenReturn("deleted-big.txt");
        Path resolved = projectRoot.resolve("deleted-big.txt");
        when(workspacePort.exists(resolved)).thenReturn(false);
        when(core.describeRevisionBlob(eq(run), any(RunRepositoryWorkspace.class), eq("base-sha"), eq("deleted-big.txt")))
                .thenReturn(new RunGitReviewCore.RevisionBlob(true, RunCodeViewService.MAX_CONTENT_BYTES + 1, false));

        RunFileDiffResult result = service.buildFileDiff(run.getId(), "deleted-big.txt");

        assertTrue(result.tooLarge());
        assertFalse(result.binary());
        assertEquals("", result.originalContent());
        Mockito.verify(core, Mockito.never()).buildFileDiff(any(), any(), any(), any());
    }

    @Test
    void diffMarksBinaryWhenBaseBlobBinaryEvenIfWorkingTreeText() throws Exception {
        // Working-tree copy is small text, but the base revision was binary: still mark is_binary
        // and never emit raw original_content.
        RunEntity run = readyRun("base-sha");
        when(core.sanitizePath("swapped.bin")).thenReturn("swapped.bin");
        Path resolved = projectRoot.resolve("swapped.bin");
        when(workspacePort.exists(resolved)).thenReturn(true);
        when(workspacePort.isDirectory(resolved)).thenReturn(false);
        when(workspacePort.size(resolved)).thenReturn(32L);
        byte[] text = new byte[]{'o', 'k'};
        when(workspacePort.readChunk(eq(resolved), eq(0L), Mockito.anyInt()))
                .thenReturn(new WorkspacePort.ReadChunkResult(0, 32, text, text.length));
        when(core.describeRevisionBlob(eq(run), any(RunRepositoryWorkspace.class), eq("base-sha"), eq("swapped.bin")))
                .thenReturn(new RunGitReviewCore.RevisionBlob(true, 64L, true));

        RunFileDiffResult result = service.buildFileDiff(run.getId(), "swapped.bin");

        assertTrue(result.binary());
        assertFalse(result.tooLarge());
        Mockito.verify(core, Mockito.never()).buildFileDiff(any(), any(), any(), any());
    }

    @Test
    void fileContentMarksBinary() throws Exception {
        RunEntity run = readyRun("base-sha");
        when(core.sanitizePath("logo.png")).thenReturn("logo.png");
        Path resolved = projectRoot.resolve("logo.png");
        when(workspacePort.exists(resolved)).thenReturn(true);
        when(workspacePort.isDirectory(resolved)).thenReturn(false);
        when(workspacePort.size(resolved)).thenReturn(64L);
        byte[] withNul = new byte[]{1, 2, 0, 4};
        when(workspacePort.readChunk(eq(resolved), eq(0L), Mockito.anyInt()))
                .thenReturn(new WorkspacePort.ReadChunkResult(0, 64, withNul, withNul.length));

        RunFileContentResult result = service.readFile(run.getId(), "logo.png");

        assertTrue(result.binary());
        assertNull(result.content());
    }

    @Test
    void changesFallBackToHeadWhenBaseShaMissing() {
        RunEntity run = readyRun(null);
        when(core.listChanges(eq(run), any(RunRepositoryWorkspace.class), any())).thenReturn(List.of());

        RunCodeChangesResult result = service.listChanges(run.getId());

        assertEquals("head", result.diffBase());
        assertTrue(result.workspaceReady());
    }
}
