package ru.hgd.sdlc.adapters.plugin.shared;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

class ProcessShellsTest {
    @TempDir
    Path tempDir;

    @Test
    void configureBashEnvironmentPrependsGitUnixToolDirectoriesOnWindows() throws Exception {
        String originalOsName = System.getProperty("os.name");
        try {
            System.setProperty("os.name", "Windows 11");
            Path gitRoot = tempDir.resolve("Git");
            Path gitBin = gitRoot.resolve("bin");
            Path gitUsrBin = gitRoot.resolve("usr").resolve("bin");
            Files.createDirectories(gitBin);
            Files.createDirectories(gitUsrBin);
            Path bash = gitBin.resolve("bash.exe");
            Files.createFile(bash);
            ProcessBuilder builder = new ProcessBuilder(List.of(bash.toString(), tempDir.resolve("script.sh").toString()));
            builder.environment().put("Path", "C:\\Windows\\System32");

            ProcessShells.configureBashEnvironment(builder);

            String path = builder.environment().get("Path");
            Assertions.assertTrue(path.startsWith(gitUsrBin + File.pathSeparator + gitBin + File.pathSeparator),
                    "Git Bash must see Unix tools before inherited Windows PATH");
        } finally {
            if (originalOsName == null) {
                System.clearProperty("os.name");
            } else {
                System.setProperty("os.name", originalOsName);
            }
        }
    }

    @Test
    void windowsBashCandidatesIncludeEnvironmentAndPathInstallations() throws Exception {
        Path localGitRoot = tempDir.resolve("Local").resolve("Programs").resolve("Git");
        Path pathGitRoot = tempDir.resolve("PortableGit");
        Path localBash = localGitRoot.resolve("usr").resolve("bin").resolve("bash.exe");
        Path pathBash = pathGitRoot.resolve("bin").resolve("bash.exe");
        Files.createDirectories(localBash.getParent());
        Files.createDirectories(pathBash.getParent());
        Files.createFile(localBash);
        Files.createFile(pathBash);

        List<Path> candidates = ProcessShells.windowsBashCandidates(Map.of(
                "LOCALAPPDATA", tempDir.resolve("Local").toString(),
                "Path", pathGitRoot.resolve("cmd").toString()
        ));

        Assertions.assertTrue(candidates.contains(localBash));
        Assertions.assertTrue(candidates.contains(pathBash));
    }
}
