package ru.hgd.sdlc.application.execution.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultProcessExecutionAdapter;
import ru.hgd.sdlc.application.execution.port.in.WorkerRunProcessState;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.ProducedArtifactPaths;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkspaceFs;
import ru.hgd.sdlc.application.execution.port.out.WorkspaceRootProvider;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.NotFoundException;

class RunWorkspaceVisibilityTest {

    @Test
    void qwenRepositoryFilesStayVisibleInTreeAndGitChanges(@TempDir Path root) throws Exception {
        Path repo = Files.createDirectory(root.resolve("main"));
        Files.createDirectories(root.resolve(".qwen/runtime"));
        Path dir = Files.createDirectories(repo.resolve(".qwen/runtime"));
        Path tracked = Files.writeString(dir.resolve("tracked.txt"), "before\n");
        git(repo, "init", "-q");
        git(repo, "add", "-f", ".qwen/runtime/tracked.txt");
        git(repo, "commit", "-qm", "fixture");
        Files.writeString(tracked, "after\n");
        Files.writeString(dir.resolve("new.txt"), "new\n");

        var id = UUID.randomUUID();
        var run = RunEntity.builder().id(id).workspaceRoot(root.toString())
                .flowSnapshotJson("{\"coding_agent\":\"qwen\"}").build();
        var runs = Mockito.mock(ExecutionRunRepository.class);
        Mockito.when(runs.findById(id)).thenReturn(Optional.of(run));
        var repositories = Mockito.mock(RunRepositoryWorkspaceService.class);
        var repository = new RunRepositoryWorkspace(id, "main", repo, null, null, null, null);
        Mockito.when(repositories.repositoriesForRun(run)).thenReturn(List.of(repository));
        var workspace = new DefaultWorkspaceAdapter();
        var paths = new RunWorkspacePaths(root::toString, new WorkspaceFs(workspace));
        var artifacts = Mockito.mock(ProducedArtifactPaths.class);
        var json = new ObjectMapper();
        var git = new RunGitReviewCore(new GitOperationProperties(), paths,
                new DefaultProcessExecutionAdapter(Mockito.mock(WorkerRunProcessState.class)), workspace, json, artifacts);
        var view = new RunCodeViewService(runs, paths, workspace, git, json, artifacts, repositories);

        assertThat(view.listTree(id, "").nodes()).extracting(node -> node.name()).containsExactlyInAnyOrder(".hgsdlc", "main");
        assertThat(view.listTree(id, "main").nodes()).extracting(node -> node.path()).containsExactly("main/.qwen/runtime");
        assertThat(view.readFile(id, "main/.qwen/runtime/tracked.txt").content()).isEqualTo("after\n");
        assertThat(view.listChanges(id).changes()).extracting(change -> change.workspacePath())
                .containsExactlyInAnyOrder("main/.qwen/runtime/tracked.txt", "main/.qwen/runtime/new.txt");

        // The same files are private when Git operates directly in the Run root.
        var flatRun = RunEntity.builder().id(id).workspaceRoot(repo.toString())
                .flowSnapshotJson(run.getFlowSnapshotJson()).build();
        assertThat(git.listChanges(flatRun, repository, new RunGitReviewCore.WorkingTreeBase("HEAD")))
                .noneMatch(change -> change.workspacePath().startsWith(".qwen/"));
    }

    private void git(Path repo, String... args) throws Exception {
        var builder = new ProcessBuilder("git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                "-c", "commit.gpgsign=false");
        builder.command().addAll(List.of(args));
        assertThat(builder.directory(repo.toFile()).inheritIO().start().waitFor()).isZero();
    }

    @Test
    void resolvesLinksBeforeExposingFilesInRunCode(@TempDir Path root) throws Exception {
        var workspace = new DefaultWorkspaceAdapter();
        var privateDir = Files.createDirectory(root.resolve(".claude-profile"));
        var session = Files.createFile(privateDir.resolve("session.jsonl"));
        var alias = Files.createSymbolicLink(root.resolve("alias"), privateDir.getFileName());
        var document = Files.createFile(root.resolve("report.txt"));

        Assertions.assertTrue(RunCodePathVisibility.isHiddenTarget(workspace, root, alias.resolve(session.getFileName())));
        Assertions.assertFalse(RunCodePathVisibility.isHiddenTarget(workspace, root, document));
    }

    @Test
    void workingTreeDiffRejectsLinksToSharedAuthAndPrivateHistory(@TempDir Path temp) throws Exception {
        var git = Mockito.mock(ProcessExecutionPort.class);
        var paths = new RunWorkspacePaths(Mockito.mock(WorkspaceRootProvider.class), Mockito.mock(WorkspaceFs.class));
        var properties = new GitOperationProperties();
        properties.setTimeoutSeconds(30);
        var core = new RunGitReviewCore(properties, paths, git, new DefaultWorkspaceAdapter(),
                new ObjectMapper(), Mockito.mock(ProducedArtifactPaths.class));
        Path root = Files.createDirectory(temp.resolve("run"));
        var run = RunEntity.builder().id(UUID.randomUUID()).workspaceRoot(root.toString()).build();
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
}
