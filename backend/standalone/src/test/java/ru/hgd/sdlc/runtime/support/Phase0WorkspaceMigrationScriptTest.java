package ru.hgd.sdlc.runtime.support;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.adapters.plugin.shared.ProcessShells;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

class Phase0WorkspaceMigrationScriptTest {

    private static final Path SCRIPT = resolveScriptPath();

    @TempDir
    Path tempDir;

    private static Path resolveScriptPath() {
        Path backendRelative = Path.of("standalone/src/main/resources/runtime/scripts/migrate-single-repo-workspaces-to-container.sh");
        if (Files.exists(backendRelative)) {
            return backendRelative;
        }
        return Path.of("backend/standalone/src/main/resources/runtime/scripts/migrate-single-repo-workspaces-to-container.sh");
    }

    @Test
    void migrationScriptDefaultsToDryRun() throws Exception {
        UUID runId = UUID.randomUUID();
        Path runRoot = createOldWorkspace(runId);

        ProcessResult result = runScript(tempDir);

        Assertions.assertEquals(0, result.exitCode(), result.stderr());
        Assertions.assertTrue(result.stdout().contains("DRY RUN"));
        Assertions.assertTrue(Files.exists(runRoot.resolve(".git")));
        Assertions.assertFalse(Files.exists(runRoot.resolve("main/.git")));
    }

    @Test
    void migrationScriptMovesRootGitWorkspaceIntoMainWhenApplyIsPassed() throws Exception {
        UUID runId = UUID.randomUUID();
        Path runRoot = createOldWorkspace(runId);

        ProcessResult result = runScript(tempDir, "--apply", "--run-id", runId.toString());

        Assertions.assertEquals(0, result.exitCode(), result.stderr());
        Assertions.assertFalse(Files.exists(runRoot.resolve(".git")));
        Assertions.assertTrue(Files.exists(runRoot.resolve("main/.git")));
        Assertions.assertTrue(Files.exists(runRoot.resolve(".hgsdlc")));
        Assertions.assertTrue(Files.exists(runRoot.resolve(".hgsdlc/migrations/phase-0-container-layout.json")));
    }

    @Test
    void migrationScriptRefusesAmbiguousWorkspaceWithBothRootGitAndMainGit() throws Exception {
        UUID runId = UUID.randomUUID();
        Path runRoot = createOldWorkspace(runId);
        Files.createDirectories(runRoot.resolve("main/.git"));

        ProcessResult result = runScript(tempDir, "--apply", "--run-id", runId.toString());

        Assertions.assertNotEquals(0, result.exitCode());
        Assertions.assertTrue(result.stderr().contains("both root .git and main/.git"));
    }

    @Test
    void migrationScriptDoesNotWriteManifestWhenMainPathAlreadyExists() throws Exception {
        UUID runId = UUID.randomUUID();
        Path runRoot = createOldWorkspace(runId);
        Files.createDirectories(runRoot.resolve("main"));

        ProcessResult result = runScript(tempDir, "--apply", "--run-id", runId.toString());

        Assertions.assertNotEquals(0, result.exitCode());
        Assertions.assertFalse(Files.exists(runRoot.resolve(".hgsdlc/migrations/phase-0-container-layout.json")));
    }

    private Path createOldWorkspace(UUID runId) throws Exception {
        Path runRoot = tempDir.resolve(runId.toString());
        Files.createDirectories(runRoot.resolve(".git"));
        Files.createDirectories(runRoot.resolve(".hgsdlc/nodes"));
        Files.createDirectories(runRoot.resolve("src"));
        Files.writeString(runRoot.resolve("src/App.java"), "class App {}\n", StandardCharsets.UTF_8);
        return runRoot;
    }

    private ProcessResult runScript(Path workspaceRoot, String... args) throws Exception {
        List<String> command = new ArrayList<>();
        command.add(ProcessShells.bashExecutable());
        command.add(SCRIPT.toString());
        command.add("--workspace-root");
        command.add(workspaceRoot.toString());
        command.addAll(Arrays.asList(args));
        ProcessBuilder builder = new ProcessBuilder(command)
                .directory(Path.of("").toAbsolutePath().toFile());
        ProcessShells.configureBashEnvironment(builder);
        Process process = builder.start();
        String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        int exitCode = process.waitFor();
        return new ProcessResult(exitCode, stdout, stderr);
    }

    private record ProcessResult(int exitCode, String stdout, String stderr) {
    }
}
