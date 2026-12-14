package ru.hgd.sdlc.application.benchmark;

import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Checks the actual Git objects, runtime artifacts, and project tree on a source workspace. */
public class BenchmarkSourceInspector implements BenchmarkLocalSourceReader {
    private final ExecutionRunRepository runs;
    private final RunRepositoryRepository runRepositories;
    private final RunWorkspacePaths paths;
    private final BenchmarkSourceAccess access;
    private final BenchmarkSourceWorkspace ownedWorkspace;

    public BenchmarkSourceInspector(ExecutionRunRepository runs, RunRepositoryRepository runRepositories,
            RunWorkspacePaths paths, BenchmarkSourceAccess access, BenchmarkSourceWorkspace ownedWorkspace) {
        this.runs = runs;
        this.runRepositories = runRepositories;
        this.paths = paths;
        this.access = access;
        this.ownedWorkspace = ownedWorkspace;
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public BenchmarkSourceHealth inspectOwnedSource(UUID runId, Identity owner, long sourceVersion, List<String> aliases, User actor) {
        if (ownedWorkspace == null) {
            throw new RunWorkerUnavailableException("Benchmark source requires its current ready worker");
        }
        RunEntity run = runs.findById(runId)
                .orElseThrow(() -> new NotFoundException("Source Run not found: " + runId));
        access.requireCurrentProjectAccess(run.getProjectId(), actor.getId());
        if (run.getResourceVersion() != sourceVersion) {
            throw new ConflictException("Benchmark source changed before verification");
        }
        if (!BenchmarkSourceAccess.isProductionSource(run)) {
            throw new ValidationException("Benchmark source must be a production Run");
        }
        return inspect(run, BenchmarkSourceAccess.normalizeAliases(aliases), owner);
    }

    private BenchmarkSourceWorkspace requireOwnedWorkspace() {
        if (ownedWorkspace == null) {
            throw new RunWorkerUnavailableException("Benchmark source requires its current ready worker");
        }
        return ownedWorkspace;
    }

    @Override
    public BenchmarkSourceHealth inspect(RunEntity run, List<String> aliases, Identity owner) {
        Instant checkedAt = Instant.now();
        try {
            if (run.getStatus() != RunStatus.COMPLETED || run.getClearedAt() != null) {
                throw new ConflictException("Source Run is not complete or workspace was cleaned");
            }
            Path root = owner == null ? paths.resolveRunWorkspaceRoot(run) : requireOwnedWorkspace().workspace(run, owner);
            Path runtime = root.resolve(".hgsdlc");
            if (!Files.isDirectory(runtime, LinkOption.NOFOLLOW_LINKS)) {
                throw new ConflictException("Source Run .hgsdlc directory is missing");
            }
            List<RunRepositoryEntity> repositories = runRepositories.findByRunIdOrderBySelectionOrderAscAliasAsc(run.getId());
            if (!repositories.stream().map(RunRepositoryEntity::getAlias).sorted().toList().equals(aliases)) {
                throw new ConflictException("Source Run repository aliases changed");
            }
            Map<String, Object> repositoryManifest = new LinkedHashMap<>();
            for (RunRepositoryEntity repository : repositories) {
                String alias = repository.getAlias();
                Path repo = root.resolve(alias).normalize();
                Path git = repo.resolve(".git");
                if (!repo.startsWith(root)) {
                    throw new ConflictException("Repository path is outside the source Run: " + alias);
                }
                if (owner != null) {
                    ownedWorkspace.requireCanonicalDirectory(repo);
                    ownedWorkspace.requireCanonicalDirectory(git);
                }
                if (!Files.isDirectory(git, LinkOption.NOFOLLOW_LINKS)
                        || Files.exists(git.resolve("objects/info/alternates"))) {
                    throw new ConflictException("Missing or non-self-contained local Git checkout: " + alias);
                }
                String base = repository.getBaseHeadSha();
                if (base == null || !base.matches("[0-9a-fA-F]{40,64}")) {
                    throw new ConflictException("Missing B[" + alias + "] base SHA");
                }
                git(run.getId(), repo, owner, "cat-file", "-e", base + "^{commit}");
                String head = git(run.getId(), repo, owner, "rev-parse", "HEAD");
                git(run.getId(), repo, owner, "cat-file", "-e", head + "^{commit}");
                git(run.getId(), repo, owner, "fsck", "--full", "--no-reflogs", "--no-dangling");
                if (!"false".equals(git(run.getId(), repo, owner, "rev-parse", "--is-shallow-repository"))) {
                    throw new ConflictException("Shallow Git checkout is unsupported: " + alias);
                }
                repositoryManifest.put(alias, Map.of("base_sha", base, "head_sha", head,
                        "repository_path", repo.toString(),
                        "project_tree_sha256", checksumProjectTree(repo)));
            }
            Map<String, Object> manifest = new LinkedHashMap<>();
            manifest.put("source_run_uuid", run.getId().toString());
            manifest.put("flow_snapshot_sha256", sha256(run.getFlowSnapshotJson().getBytes(StandardCharsets.UTF_8)));
            manifest.put("repositories", repositoryManifest);
            manifest.put("runtime_artifacts_sha256", checksumTree(runtime));
            return new BenchmarkSourceHealth(checkedAt, "HEALTHY", null, manifest);
        } catch (RunWorkerUnavailableException unavailable) {
            throw unavailable;
        } catch (IOException | RuntimeException ex) {
            return new BenchmarkSourceHealth(checkedAt, "UNAVAILABLE", ex.getMessage(), Map.of());
        }
    }

    private static Map<String, String> checksumTree(Path root) throws IOException {
        Map<String, String> checksums = new LinkedHashMap<>();
        try (var files = Files.walk(root)) {
            for (Path file : files.sorted(Comparator.comparing(Path::toString)).toList()) {
                if (Files.isSymbolicLink(file)) throw new IOException("Symlink in runtime artifacts: " + file);
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                try (InputStream input = Files.newInputStream(file)) {
                    MessageDigest digest = digest();
                    byte[] buffer = new byte[8192];
                    int length;
                    while ((length = input.read(buffer)) >= 0) digest.update(buffer, 0, length);
                    checksums.put(root.relativize(file).toString(), hex(digest.digest()));
                }
            }
        }
        return checksums;
    }

    private static String checksumProjectTree(Path root) throws IOException {
        MessageDigest tree = digest();
        try (var paths = Files.walk(root)) {
            for (Path file : paths.sorted(Comparator.comparing(Path::toString)).toList()) {
                Path relative = root.relativize(file);
                if (relative.getNameCount() == 0 || relative.startsWith(".git") || relative.startsWith(".hgsdlc")) continue;
                if (Files.isSymbolicLink(file)) throw new IOException("Project checkout contains a symlink: " + file);
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                tree.update(relative.toString().getBytes(StandardCharsets.UTF_8));
                try (InputStream input = Files.newInputStream(file)) {
                    byte[] buffer = new byte[8192]; int n;
                    while ((n = input.read(buffer)) >= 0) tree.update(buffer, 0, n);
                }
            }
        }
        return hex(tree.digest());
    }

    private String git(UUID sourceRunId, Path repo, Identity owner, String... arguments) throws IOException {
        if (owner != null) {
            return ownedWorkspace.git(sourceRunId, repo, arguments);
        }
        List<String> command = new ArrayList<>();
        command.add("git");
        command.add("-C");
        command.add(repo.toString());
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        try {
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IOException("Local Git validation timed out: " + repo);
            }
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            if (process.exitValue() != 0) throw new IOException("Local Git validation failed: " + output);
            return output;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Local Git validation interrupted", ex);
        }
    }

    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    private static String sha256(byte[] data) { return hex(digest().digest(data)); }
    private static String hex(byte[] data) { return java.util.HexFormat.of().formatHex(data); }
}
