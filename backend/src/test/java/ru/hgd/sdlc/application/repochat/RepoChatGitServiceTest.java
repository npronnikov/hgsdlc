package ru.hgd.sdlc.application.repochat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.repochat.service.RepoChatChange;
import ru.hgd.sdlc.application.repochat.service.RepoChatGitService;
import ru.hgd.sdlc.application.settings.ScmGitAuthService;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Песочница чата на настоящем git: clone без сохранения credentials, изменения через временный
 * индекс (индекс рабочей копии не трогается) и патч, применимый {@code git apply}.
 */
class RepoChatGitServiceTest {
    private static final List<String> EXCLUDED = List.of(".hgsdlc", ".claude/settings.json");

    @TempDir
    Path tmp;

    private RepoChatGitService service;
    private Path origin;
    private Path repo;
    private Path serviceDir;

    @BeforeEach
    void setUp() throws Exception {
        service = new RepoChatGitService(new LocalProcessPort(), new ScmGitAuthService(), new GitOperationProperties());
        Path source = tmp.resolve("source");
        Files.createDirectories(source);
        git(source, "init", "-q", "-b", "main");
        Files.writeString(source.resolve("a.txt"), "one\ntwo\n");
        Files.write(source.resolve("image.bin"), new byte[] {0, 1, 2, 3});
        Files.createDirectories(source.resolve(".claude"));
        Files.writeString(source.resolve(".claude/settings.json"), "{\"tracked\":true}\n");
        git(source, "add", "-A");
        git(source, "-c", "user.name=t", "-c", "user.email=t@e", "commit", "-q", "-m", "init");
        origin = tmp.resolve("origin.git");
        git(tmp, "clone", "-q", "--bare", source.toString(), origin.toString());
        Path chatRoot = tmp.resolve("chat");
        repo = chatRoot.resolve("main");
        serviceDir = chatRoot.resolve(".repo-chat");
        Files.createDirectories(chatRoot);
    }

    @Test
    void clonesBaseBranchWithoutPersistingCredentials() throws Exception {
        String base = cloneSandbox();

        assertThat(base).hasSize(40);
        String config = Files.readString(repo.resolve(".git/config"));
        assertThat(config).doesNotContainIgnoringCase("extraheader").doesNotContainIgnoringCase("authorization");
        assertThat(Files.readString(repo.resolve(".git/info/exclude"))).contains("/.hgsdlc");
    }

    @Test
    void resolvesRemoteDefaultBranch() throws Exception {
        git(origin, "symbolic-ref", "HEAD", "refs/heads/trunk");
        git(origin, "branch", "-m", "main", "trunk");

        git(origin, "branch", "feature/x", "trunk");
        RepoChatGitService.RemoteBranches remote = service.listRemoteBranches(origin.toString(), null);
        assertThat(remote.defaultBranch()).isEqualTo("trunk");
        assertThat(remote.branches()).containsExactly("feature/x", "trunk");
        assertThat(service.resolveDefaultBranch(origin.toString(), null)).isEqualTo("trunk");
        assertThat(service.resolveDefaultBranch(tmp.resolve("missing.git").toString(), null)).isNull();
    }

    @Test
    void listsChangesExcludingSandboxFilesAndKeepsWorkingIndex() throws Exception {
        String base = cloneSandbox();
        Files.writeString(repo.resolve("a.txt"), "one\nTWO\nthree\n");
        Files.writeString(repo.resolve("new.txt"), "fresh\n");
        Files.write(repo.resolve("image.bin"), new byte[] {9, 9, 9});
        Files.createDirectories(repo.resolve(".hgsdlc"));
        Files.writeString(repo.resolve(".hgsdlc/state.json"), "{}");
        Files.writeString(repo.resolve(".claude/settings.json"), "{\"materialized\":true}\n");

        List<RepoChatChange> changes = service.listChanges(repo, serviceDir, base, EXCLUDED);

        assertThat(changes).extracting(RepoChatChange::path)
                .containsExactlyInAnyOrder("a.txt", "new.txt", "image.bin");
        RepoChatChange modified = changes.stream().filter(c -> c.path().equals("a.txt")).findFirst().orElseThrow();
        assertThat(modified.status()).isEqualTo("M");
        assertThat(modified.additions()).isEqualTo(2);
        assertThat(modified.deletions()).isEqualTo(1);
        RepoChatChange binary = changes.stream().filter(c -> c.path().equals("image.bin")).findFirst().orElseThrow();
        assertThat(binary.additions()).isNull();
        assertThat(changes.stream().filter(c -> c.path().equals("new.txt")).findFirst().orElseThrow().status())
                .isEqualTo("A");
        assertThat(git(repo, "diff", "--cached", "--name-only")).isEmpty();
        assertThat(git(repo, "status", "--porcelain")).contains("?? new.txt");
    }

    @Test
    void patchAppliesCleanlyToBaseCommit() throws Exception {
        String base = cloneSandbox();
        Files.writeString(repo.resolve("a.txt"), "one\nchanged\n");
        Files.createDirectories(repo.resolve("dir"));
        Files.writeString(repo.resolve("dir/new.txt"), "fresh\n");
        Files.write(repo.resolve("image.bin"), new byte[] {7, 0, 7});
        Files.delete(repo.resolve(".claude/settings.json"));
        // текст не в UTF-8 (windows-1251): патч и diff не должны ни падать, ни перекодировать байты
        byte[] legacy = "Привет, мир\n".getBytes(java.nio.charset.Charset.forName("windows-1251"));
        Files.write(repo.resolve("legacy.txt"), legacy);

        byte[] patch = Files.readAllBytes(service.buildPatch(repo, serviceDir, base, EXCLUDED));
        assertThat(service.fileDiff(repo, serviceDir, base, "legacy.txt", EXCLUDED)).contains("legacy.txt");

        Path target = tmp.resolve("target");
        git(tmp, "clone", "-q", origin.toString(), target.toString());
        Path patchFile = tmp.resolve("chat.patch");
        Files.write(patchFile, patch);
        git(target, "apply", patchFile.toString());
        assertThat(Files.readString(target.resolve("a.txt"))).isEqualTo("one\nchanged\n");
        assertThat(Files.readString(target.resolve("dir/new.txt"))).isEqualTo("fresh\n");
        assertThat(Files.readAllBytes(target.resolve("image.bin"))).containsExactly(7, 0, 7);
        assertThat(Files.readAllBytes(target.resolve("legacy.txt"))).isEqualTo(legacy);
        assertThat(target.resolve(".claude/settings.json")).exists();
    }

    @Test
    void fileDiffCoversUntrackedFilesAndRejectsEscapingPaths() throws Exception {
        String base = cloneSandbox();
        Files.writeString(repo.resolve("new.txt"), "fresh\n");

        assertThat(service.fileDiff(repo, serviceDir, base, "new.txt", EXCLUDED)).contains("+fresh");
        String spaced = " new file ";
        Files.writeString(repo.resolve(spaced), "exact path");
        assertThat(service.fileDiff(repo, serviceDir, base, spaced, EXCLUDED)).contains("+exact path");
        Files.writeString(repo.resolve("[id].tsx"), "selected");
        Files.writeString(repo.resolve("i.tsx"), "unrelated");
        assertThat(service.fileDiff(repo, serviceDir, base, "[id].tsx", EXCLUDED))
                .contains("+selected").doesNotContain("unrelated");
        assertThatThrownBy(() -> service.fileDiff(repo, serviceDir, base, "../outside", EXCLUDED))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> service.fileDiff(repo, serviceDir, base, "/etc/passwd", EXCLUDED))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    void snapshotIndexIsReusedAndFollowsRevertsDeletionsAndCorruption() throws Exception {
        String base = cloneSandbox();
        Files.writeString(repo.resolve("a.txt"), "one\nTWO\n");
        Files.writeString(repo.resolve("new.txt"), "fresh\n");

        assertThat(service.listChanges(repo, serviceDir, base, EXCLUDED)).extracting(RepoChatChange::path)
                .containsExactlyInAnyOrder("a.txt", "new.txt");
        Path index = serviceDir.resolve("snapshot.index");
        assertThat(index).exists();

        // откат правки и удаление нового файла видны через переиспользованный индекс
        Files.writeString(repo.resolve("a.txt"), "one\ntwo\n");
        Files.delete(repo.resolve("new.txt"));
        assertThat(service.listChanges(repo, serviceDir, base, EXCLUDED)).isEmpty();

        // повреждённый индекс пересобирается с нуля
        Files.writeString(index, "garbage");
        Files.writeString(repo.resolve("other.txt"), "x\n");
        assertThat(service.listChanges(repo, serviceDir, base, EXCLUDED)).extracting(RepoChatChange::path)
                .containsExactly("other.txt");
        assertThat(git(repo, "diff", "--cached", "--name-only")).isEmpty();
    }

    @Test
    void patchIgnoresNewlyIgnoredFilesAfterPreview() throws Exception {
        String base = cloneSandbox();
        Files.writeString(repo.resolve("generated.txt"), "generated");
        service.listChanges(repo, serviceDir, base, EXCLUDED);
        Files.writeString(repo.resolve(".gitignore"), "generated.txt\n");
        byte[] afterPreview = Files.readAllBytes(service.buildPatch(repo, serviceDir, base, EXCLUDED));
        Files.delete(serviceDir.resolve("snapshot.index"));
        assertThat(afterPreview).isEqualTo(Files.readAllBytes(service.buildPatch(repo, serviceDir, base, EXCLUDED)));
    }

    @Test
    void fileDiffOfRenamedFileShowsRenameNotAddition() throws Exception {
        String base = cloneSandbox();
        Files.move(repo.resolve("a.txt"), repo.resolve("b.txt"));

        RepoChatChange renamed = service.listChanges(repo, serviceDir, base, EXCLUDED).stream()
                .filter(c -> c.path().equals("b.txt")).findFirst().orElseThrow();
        assertThat(renamed.status()).isEqualTo("R");
        assertThat(renamed.oldPath()).isEqualTo("a.txt");
        String diff = service.fileDiff(repo, serviceDir, base, "b.txt", EXCLUDED);
        assertThat(diff).contains("rename from a.txt").contains("rename to b.txt").doesNotContain("new file mode");
    }

    @Test
    void failedCloneReportsSanitizedError() {
        assertThatThrownBy(() -> service.cloneRepository(repo, serviceDir,
                "file://" + tmp.resolve("missing.git"), "main", null, EXCLUDED))
                .isInstanceOf(ValidationException.class)
                .hasMessageStartingWith("git clone failed");
    }

    private String cloneSandbox() {
        return service.cloneRepository(repo, serviceDir, "file://" + origin, "main", null, EXCLUDED);
    }

    private static String git(Path dir, String... args) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add("git");
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).directory(dir.toFile()).redirectErrorStream(true).start();
        String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (process.waitFor() != 0) {
            throw new IllegalStateException("git " + String.join(" ", args) + " failed: " + out);
        }
        return out.trim();
    }

    /** Минимальный ProcessExecutionPort: stdout/stderr в файлы, окружение поверх родительского. */
    private static final class LocalProcessPort implements ProcessExecutionPort {
        @Override
        public ProcessExecutionResult execute(ProcessExecutionRequest request) throws IOException {
            Files.createDirectories(request.stdoutPath().getParent());
            ProcessBuilder builder = new ProcessBuilder(request.command())
                    .directory(request.workingDirectory().toFile())
                    .redirectOutput(request.stdoutPath().toFile())
                    .redirectError(request.stderrPath().toFile());
            builder.environment().putAll(request.environment());
            try {
                int exit = builder.start().waitFor();
                return new ProcessExecutionResult(exit,
                        new String(Files.readAllBytes(request.stdoutPath()), StandardCharsets.UTF_8),
                        new String(Files.readAllBytes(request.stderrPath()), StandardCharsets.UTF_8),
                        request.stdoutPath().toString(), request.stderrPath().toString());
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException(ex);
            }
        }
    }
}
