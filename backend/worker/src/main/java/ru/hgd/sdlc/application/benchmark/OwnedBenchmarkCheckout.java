package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Component
@RequiredArgsConstructor
@Conditional(WorkerExecutionMode.V2Schema.class)
public class OwnedBenchmarkCheckout {
    private static final String LAUNCH_BASE_REF = "refs/hgsdlc/launch-base";

    private final BenchmarkCaseOwnership ownership;
    private final BenchmarkSourceWorkspace sourceWorkspace;
    private final BenchmarkLocalSourceReader sourceReader;
    private final RunWorkspacePaths paths;
    private final ObjectMapper json;

    Map<String, String> prepare(Identity owner, RunEntity source, RunEntity candidate, String frozenManifestJson,
            List<String> aliases, Runnable requireCurrentClaim) throws IOException {
        if (!candidate.isBenchmarkProtected() || candidate.getLaunchSource() != RunLaunchSource.BENCHMARK
                || candidate.getStatus() != RunStatus.CREATED || candidate.getClearedAt() != null
                || candidate.getId().equals(source.getId()) || !candidate.getProjectId().equals(source.getProjectId())) {
            throw new IOException("Candidate Run cannot be prepared");
        }
        var normalizedAliases = BenchmarkSourceAccess.normalizeAliases(aliases);
        requireCurrentClaim.run();
        ownership.requireRunOwner(candidate.getId(), owner);
        Path sourceRoot = sourceWorkspace.workspace(source, owner);
        Path candidateRoot = paths.resolveRunWorkspaceRoot(sourceRoot.getParent().toString(), candidate.getId());
        if (!sourceRoot.toString().equals(source.getWorkspaceRoot())
                || !candidateRoot.toString().equals(candidate.getWorkspaceRoot())) {
            throw new IOException("Benchmark Run workspace does not match the registered worker");
        }

        for (String alias : normalizedAliases) {
            requireCurrentClaim.run();
            requireLocalObjectStore(sourceRoot.resolve(alias));
        }
        requireCurrentClaim.run();
        var health = sourceReader.inspect(source, normalizedAliases, owner);
        String changeReason = BenchmarkSourceAccess.manifestChangeReason(json, frozenManifestJson, health);
        if (changeReason != null) {
            throw new IOException("Source Run workspace changed: " + changeReason);
        }
        var repositories = json.readTree(frozenManifestJson).path("repositories");
        Map<String, String> bases = new LinkedHashMap<>();
        for (String alias : normalizedAliases) {
            String base = repositories.path(alias).path("base_sha").asText("");
            if (!base.matches("[0-9a-fA-F]{40}|[0-9a-fA-F]{64}")) {
                throw new IOException("B[" + alias + "] is missing or invalid");
            }
            bases.put(alias, base.toLowerCase(Locale.ROOT));
        }

        requireCurrentClaim.run();
        try {
            Files.createDirectory(candidateRoot);
        } catch (FileAlreadyExistsException retry) {
            // A previous claim may have created the Run root and published some checkouts.
        }
        sourceWorkspace.requireCanonicalDirectory(candidateRoot);
        for (var entry : bases.entrySet()) {
            requireCurrentClaim.run();
            String alias = entry.getKey();
            Path sourceRepo = sourceRoot.resolve(alias);
            Path candidateRepo = candidateRoot.resolve(alias);
            requireLocalObjectStore(sourceRepo);
            prepareAlias(candidate, sourceRepo, candidateRepo, entry.getValue(), requireCurrentClaim);
        }
        requireCurrentClaim.run();
        return Map.copyOf(bases);
    }

    private void prepareAlias(RunEntity candidate, Path source, Path destination, String base,
            Runnable requireCurrentClaim) throws IOException {
        if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
            requirePrepared(candidate, destination, base, requireCurrentClaim);
            return;
        }
        requireCurrentClaim.run();
        Path staged = Files.createTempDirectory(destination.getParent(), ".benchmark-checkout-");
        try {
            String format = base.length() == 40 ? "sha1" : "sha256";
            git(candidate, staged, requireCurrentClaim, "init", "--template=", "--object-format=" + format);
            requireCurrentClaim.run();
            Path gitInfo = Files.createDirectory(staged.resolve(".git/info"));
            Files.createFile(gitInfo.resolve("exclude"));
            // Fetch B and its ancestry without making the source Run's later commits available to the candidate.
            git(candidate, staged, requireCurrentClaim, "fetch", "--no-tags", "--no-recurse-submodules",
                    "--no-write-fetch-head", "--no-auto-gc", "--", source.toString(), base + ":" + LAUNCH_BASE_REF);
            git(candidate, staged, requireCurrentClaim, "checkout", "--no-track", "--no-recurse-submodules", "-b",
                    candidate.getWorkBranch(), base);
            requirePrepared(candidate, staged, base, requireCurrentClaim);
            requireCurrentClaim.run();
            sourceWorkspace.requireCanonicalDirectory(destination.getParent());
            Files.move(staged, destination, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException failure) {
            try {
                FileSystemUtils.deleteRecursively(staged);
            } catch (IOException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    private void requirePrepared(RunEntity candidate, Path repo, String base, Runnable requireCurrentClaim)
            throws IOException {
        requireCurrentClaim.run();
        requireLocalObjectStore(repo);
        if (!repo.equals(Path.of(git(candidate, repo, requireCurrentClaim, "rev-parse", "--show-toplevel")))) {
            throw new IOException("Candidate Git worktree is redirected: " + repo.getFileName());
        }
        String head = git(candidate, repo, requireCurrentClaim, "rev-parse", "--verify", "HEAD^{commit}");
        String pinned = git(candidate, repo, requireCurrentClaim, "rev-parse", "--verify", LAUNCH_BASE_REF + "^{commit}");
        if (!base.equals(head) || !base.equals(pinned)) {
            throw new IOException("Candidate HEAD or launch pin differs from frozen B: " + repo.getFileName());
        }
        String branch = git(candidate, repo, requireCurrentClaim, "symbolic-ref", "HEAD");
        if (!branch.equals("refs/heads/" + candidate.getWorkBranch())) {
            throw new IOException("Candidate branch differs from the Run: " + repo.getFileName());
        }
        if (!git(candidate, repo, requireCurrentClaim, "status", "--porcelain", "--untracked-files=all").isEmpty()) {
            throw new IOException("Candidate worktree has unexpected changes: " + repo.getFileName());
        }
    }

    private void requireLocalObjectStore(Path repo) throws IOException {
        Path git = repo.resolve(".git");
        Path objects = git.resolve("objects");
        sourceWorkspace.requireCanonicalDirectory(repo);
        sourceWorkspace.requireCanonicalDirectory(git);
        sourceWorkspace.requireCanonicalDirectory(objects);
        for (Path directory : List.of(objects.resolve("info"), objects.resolve("pack"))) {
            if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
                sourceWorkspace.requireCanonicalDirectory(directory);
            }
        }
        if (Files.exists(git.resolve("commondir"), LinkOption.NOFOLLOW_LINKS)
                || Files.exists(objects.resolve("info/alternates"), LinkOption.NOFOLLOW_LINKS)
                || Files.exists(objects.resolve("info/http-alternates"), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Benchmark Git checkout uses an external object store: " + repo.getFileName());
        }
    }

    private String git(RunEntity candidate, Path repo, Runnable requireCurrentClaim, String... args) throws IOException {
        requireCurrentClaim.run();
        String[] localOptions = {"-c", "protocol.allow=never", "-c", "protocol.file.allow=always",
                "-c", "core.hooksPath=" + repo.resolve(".git/disabled-hooks")};
        var arguments = new ArrayList<>(List.of(localOptions));
        arguments.addAll(List.of(args));
        return sourceWorkspace.git(candidate.getId(), repo, 120, true, arguments.toArray(String[]::new));
    }
}
