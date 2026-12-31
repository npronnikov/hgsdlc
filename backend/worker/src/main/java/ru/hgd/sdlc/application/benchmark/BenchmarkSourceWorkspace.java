package ru.hgd.sdlc.application.benchmark;

import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;
import ru.hgd.sdlc.application.execution.port.in.BenchmarkSourceRuns.Source;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Resolves Benchmark workspaces and runs local Git on the assigned worker. */
public class BenchmarkSourceWorkspace {
    private final BenchmarkCaseOwnership ownership;
    private final WorkerRegistrationSession localWorker;
    private final RunWorkspacePaths paths;
    private final ProcessExecutionPort processes;

    public BenchmarkSourceWorkspace(BenchmarkCaseOwnership ownership, WorkerRegistrationSession localWorker,
            RunWorkspacePaths paths, ProcessExecutionPort processes) {
        this.ownership = ownership;
        this.localWorker = localWorker;
        this.paths = paths;
        this.processes = processes;
    }

    Path workspace(Source source, Identity identity) throws IOException {
        if (!localWorker.acceptsWork() || !identity.equals(localWorker.identity())) {
            throw unavailable();
        }
        ownership.requireRunOwner(source.id(), identity);
        String registeredRoot = ownership.requireReadyWorkspaceRoot(identity);
        var expected = paths.resolveRunWorkspaceRoot(registeredRoot, source.id());
        if (!expected.equals(paths.resolveRunRoot(source.workspaceRoot(), source.id()))) {
            throw new IOException("Source Run workspace does not match the registered worker");
        }
        requireCanonicalDirectory(expected);
        return expected;
    }

    void requireCanonicalDirectory(Path path) throws IOException {
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) || !path.equals(path.toRealPath())) {
            throw new IOException("Benchmark Run contains a missing or redirected directory: " + path.getFileName());
        }
    }

    // A Git child can execute repository filters. Export only the frozen commit and its
    // ancestors through stdout, so no child ever needs access to both Run directories.
    void exportBase(UUID runId, Path repo, String base, Path bundle) throws IOException {
        var command = List.of("sh", "-ec", """
                printf '# v3 git bundle\\n@object-format=%s\\n%s refs/heads/base\\n\\n' "$1" "$2"
                printf '%s\\n' "$2" | git -c protocol.allow=never pack-objects --revs --stdout
                """, "export-base", base.length() == 40 ? "sha1" : "sha256", base);
        Path stderr = Files.createTempFile("hgsdlc-benchmark-export-", ".stderr");
        try {
            var result = processes.execute(new ProcessExecutionRequest(runId, command, repo,
                    Map.of("GIT_NO_LAZY_FETCH", "1", "GIT_NO_REPLACE_OBJECTS", "1"),
                    120, bundle, stderr, false, 1).withSandbox(ProcessExecutionPort.Sandbox.project(repo)));
            if (result.exitCode() != 0) {
                throw new IOException("Cannot export benchmark base for " + repo.getFileName());
            }
        } finally {
            Files.deleteIfExists(stderr);
        }
    }

    String git(UUID sourceRunId, Path repo, String... arguments) throws IOException {
        return git(sourceRunId, repo, 30, false, arguments);
    }

    String git(UUID runId, Path repo, int timeout, boolean cancelOnRunCancellation, String... arguments)
            throws IOException {
        var command = new ArrayList<>(List.of("git", "-C", repo.toString()));
        command.addAll(List.of(arguments));
        Path scratch = Files.createTempDirectory("hgsdlc-benchmark-git-");
        Path stdout = scratch.resolve("stdout");
        Path stderr = scratch.resolve("stderr");
        try {
            var result = processes.execute(new ProcessExecutionRequest(runId, command, repo,
                    Map.of("GIT_OPTIONAL_LOCKS", "0", "GIT_NO_LAZY_FETCH", "1", "GIT_NO_REPLACE_OBJECTS", "1"),
                    timeout, stdout, stderr, cancelOnRunCancellation, 64 * 1024)
                    .withSandbox(ProcessExecutionPort.Sandbox.project(repo)));
            if (result.exitCode() != 0) {
                throw new IOException("Local Git validation failed: " + result.stderr().strip());
            }
            return result.stdout().strip();
        } finally {
            Files.deleteIfExists(stdout);
            Files.deleteIfExists(stderr);
            Files.deleteIfExists(scratch);
        }
    }

    private static RunWorkerUnavailableException unavailable() {
        return new RunWorkerUnavailableException("Benchmark source requires its current ready worker");
    }
}
