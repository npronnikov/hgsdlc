package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The evidence collector and Final Judge must hash and verify the same files and Git content. */
final class BenchmarkEvidenceFiles {
    private BenchmarkEvidenceFiles() {}

    static void requireChecksum(Path file, String expected) throws IOException {
        if (!Files.isRegularFile(file) || !hash(file).equals(expected)) {
            throw new IOException("Frozen evidence file is missing or changed: " + file.getFileName());
        }
    }

    @FunctionalInterface
    interface Git {
        String run(boolean allowDifference, String... arguments) throws IOException;
    }

    static String patch(Path repository, String base, boolean owned, Git git) throws IOException {
        StringBuilder output = new StringBuilder();
        output.append("# tracked and staged relative to ").append(base).append('\n');
        var diff = new ArrayList<>(List.of("diff", "--binary"));
        if (owned) {
            diff.addAll(List.of("--no-ext-diff", "--no-textconv"));
        }
        diff.addAll(List.of(base, "--", ".", ":(exclude).hgsdlc/**"));
        output.append(git.run(false, diff.toArray(String[]::new)));
        output.append("\n# untracked project files\n");
        String names = git.run(false, "ls-files", "--others", "--exclude-standard", "-z");
        for (String name : names.split("\u0000")) {
            if (name.isBlank() || name.equals(".hgsdlc") || name.startsWith(".hgsdlc/")) continue;
            Path file = repository.resolve(name).normalize();
            if (!file.startsWith(repository)) throw new IOException("Untracked file escapes repository");
            output.append(git.run(true, "diff", "--no-index", "--binary", "--", "/dev/null", file.toString()));
        }
        return output.toString();
    }

    static void requireLocalRepository(Path repo) throws IOException {
        Path git = repo.resolve(".git");
        Path objects = git.resolve("objects");
        requireRealDirectory(repo);
        requireRealDirectory(git);
        requireRealDirectory(objects);
        for (Path dir : List.of(objects.resolve("info"), objects.resolve("pack"))) {
            if (Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) requireRealDirectory(dir);
        }
        if (Files.exists(git.resolve("commondir"), LinkOption.NOFOLLOW_LINKS)
                || Files.exists(objects.resolve("info/alternates"), LinkOption.NOFOLLOW_LINKS)
                || Files.exists(objects.resolve("info/http-alternates"), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Benchmark Git checkout uses an external object store: " + repo.getFileName());
        }
        try (var files = Files.walk(repo)) {
            if (files.anyMatch(Files::isSymbolicLink)) {
                throw new IOException("Benchmark Git checkout contains a symbolic link: " + repo.getFileName());
            }
        }
    }

    static void requireRealDirectory(Path directory) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) || !directory.equals(directory.toRealPath())) {
            throw new IOException("Missing or redirected benchmark directory: " + directory.getFileName());
        }
    }

    record RepositoryEvidence(String head, String patch) {}

    static RepositoryEvidence collectRepository(ProcessExecutionPort processes, UUID caseId, Path scratch,
            Path repo, String base, Runnable requireCurrent) throws IOException {
        requireCurrent.run();
        requireLocalRepository(repo);
        if (!base.matches("[0-9a-fA-F]{40}|[0-9a-fA-F]{64}")) {
            throw new IOException("Missing or invalid base commit: " + repo.getFileName());
        }
        Git git = (allowDifference, arguments) -> {
            requireCurrent.run();
            var command = new ArrayList<>(List.of("git", "-C", repo.toString(),
                    "-c", "protocol.allow=never", "-c", "core.hooksPath=" + repo.resolve(".git/disabled-hooks")));
            command.addAll(List.of(arguments));
            var stdout = scratch.resolve("git.stdout");
            var stderr = scratch.resolve("git.stderr");
            try {
                var result = processes.execute(new ProcessExecutionRequest(caseId, command, repo,
                        Map.of("GIT_OPTIONAL_LOCKS", "0", "GIT_NO_LAZY_FETCH", "1", "GIT_NO_REPLACE_OBJECTS", "1"),
                        120, stdout, stderr, false).withSandbox(ProcessExecutionPort.Sandbox.project(repo)));
                if (result.exitCode() != 0 && !(allowDifference && result.exitCode() == 1)) {
                    throw new IOException("Local Git evidence command failed: " + repo.getFileName());
                }
                return result.stdout();
            } finally {
                Files.deleteIfExists(stdout);
                Files.deleteIfExists(stderr);
            }
        };
        if (!repo.toString().equals(git.run(false, "rev-parse", "--show-toplevel").strip())) {
            throw new IOException("Benchmark Git worktree is redirected: " + repo.getFileName());
        }
        git.run(false, "cat-file", "-e", base + "^{commit}");
        String head = git.run(false, "rev-parse", "--verify", "HEAD^{commit}").strip();
        return new RepositoryEvidence(head, patch(repo, base, true, git));
    }

    static void verifyLiveRepositories(ProcessExecutionPort processes, UUID caseId, Path scratch,
            Path sourceRoot, Path candidateRoot, JsonNode aliasesManifest, Runnable requireCurrent) throws IOException {
        var aliases = new ArrayList<String>();
        aliasesManifest.fieldNames().forEachRemaining(aliases::add);
        for (String alias : BenchmarkSourceAccess.normalizeAliases(aliases)) {
            var aliasManifest = aliasesManifest.path(alias);
            String base = aliasManifest.path("base_sha").asText("");
            var source = collectRepository(processes, caseId, scratch, sourceRoot.resolve(alias), base, requireCurrent);
            var candidate = collectRepository(processes, caseId, scratch, candidateRoot.resolve(alias), base, requireCurrent);
            verifyLiveRepository(alias, source, aliasManifest.path("source_head_sha").asText(),
                    aliasManifest.path("base_patch_sha256").asText());
            verifyLiveRepository(alias, candidate, aliasManifest.path("candidate_head_sha").asText(),
                    aliasManifest.path("challenger_patch_sha256").asText());
        }
    }

    private static void verifyLiveRepository(String alias, RepositoryEvidence live, String head, String checksum)
            throws IOException {
        String patchHash = HexFormat.of().formatHex(digest().digest(live.patch().getBytes(StandardCharsets.UTF_8)));
        if (!live.head().equals(head) || !patchHash.equals(checksum)) {
            throw new IOException("Live benchmark repository differs from frozen evidence: " + alias);
        }
    }

    /** The basket, evidence collector and Judge use the same set of Run artifacts. */
    static Map<String, String> runtimeChecksums(Path root) throws IOException {
        requireRealDirectory(root);
        Path serviceDirectory = root.resolve(BenchmarkSourceAccess.RUNTIME_DIRECTORY);
        List<Path> files = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes attributes) {
                // Prune before visiting files: a concurrent review may create or remove its logs.
                return directory.equals(serviceDirectory) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                if (attributes.isSymbolicLink()) {
                    throw new IOException("Benchmark runtime contains a symlink: " + file.getFileName());
                }
                if (attributes.isRegularFile()) files.add(file);
                return FileVisitResult.CONTINUE;
            }
        });
        files.sort(Comparator.comparing(Path::toString));
        Map<String, String> checksums = new LinkedHashMap<>();
        for (Path file : files) {
            checksums.put(root.relativize(file).toString(), hash(file));
        }
        return checksums;
    }

    static String runtimeHash(Path root) throws IOException {
        MessageDigest digest = digest();
        runtimeChecksums(root).forEach((path, checksum) -> {
            digest.update(path.getBytes(StandardCharsets.UTF_8));
            digest.update(checksum.getBytes(StandardCharsets.US_ASCII));
        });
        return HexFormat.of().formatHex(digest.digest());
    }

    static String hash(Path file) throws IOException {
        MessageDigest digest = digest();
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192]; int n;
            while ((n = input.read(buffer)) >= 0) digest.update(buffer, 0, n);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
}
