package ru.hgd.sdlc.application.benchmark;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Entry;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Admits source inspection only inside the current owner's workspace on the DB2 schema. */
@Component
@RequiredArgsConstructor
@Conditional(WorkerExecutionMode.V2Schema.class)
class BenchmarkCaseOwnership {
    private final ObjectProvider<WorkerRegistrationSession> localWorkers;
    private final WorkerRegistryRepository registry;
    private final RunWorkerQueueRepository queue;
    private final RunWorkspacePaths paths;
    private final ProcessExecutionPort processes;

    Identity sourceOwner(UUID sourceRunId) {
        return queue.findOwner(sourceRunId).flatMap(registry::findByWorkerId)
                .filter(row -> row.state() == State.READY)
                .map(row -> row.registration().identity())
                .orElseThrow(BenchmarkCaseOwnership::unavailable);
    }

    void requireRunOwner(UUID runId, Identity identity) {
        if (queue.findOwner(runId).filter(identity.workerId()::equals).isEmpty()) {
            throw unavailable();
        }
    }

    void lockOwners(Set<Identity> identities) {
        if (!registry.lockReadyIncarnations(identities)) {
            throw unavailable();
        }
    }

    void lockReadyWorker(String workerId) {
        var identity = registry.findByWorkerId(workerId)
                .filter(row -> row.state() == State.READY)
                .map(row -> row.registration().identity())
                .orElseThrow(BenchmarkCaseOwnership::unavailable);
        lockOwners(Set.of(identity));
    }

    Path workspace(RunEntity source, Identity identity) throws IOException {
        var local = localWorkers.getIfAvailable();
        if (local == null || !local.acceptsWork() || !identity.equals(local.identity())) {
            throw unavailable();
        }
        requireRunOwner(source.getId(), identity);
        var registered = requireReadyRegistration(identity).registration();
        var expected = paths.resolveRunWorkspaceRoot(registered.workspaceRoot(), source.getId());
        if (!expected.equals(paths.resolveRunWorkspaceRoot(source))) {
            throw new IOException("Source Run workspace does not match the registered worker");
        }
        requireCanonicalDirectory(expected);
        return expected;
    }

    private Entry requireReadyRegistration(Identity identity) {
        return registry.findByWorkerId(identity.workerId())
                .filter(row -> row.state() == State.READY && row.registration().identity().equals(identity))
                .orElseThrow(BenchmarkCaseOwnership::unavailable);
    }

    void requireCanonicalDirectory(Path path) throws IOException {
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) || !path.equals(path.toRealPath())) {
            throw new IOException("Benchmark Run contains a missing or redirected directory: " + path.getFileName());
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
                    timeout, stdout, stderr, cancelOnRunCancellation, 64 * 1024));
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
