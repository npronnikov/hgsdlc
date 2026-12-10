package ru.hgd.sdlc.application.benchmark;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Entry;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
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
import java.util.UUID;

/** Admits source inspection only inside the current owner's workspace on the DB2 schema. */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "hgsdlc.worker.schema-v2.enabled", havingValue = "true")
class BenchmarkCaseOwnership {
    private final ObjectProvider<WorkerRegistrationSession> localWorkers;
    private final WorkerRegistryRepository registry;
    private final RunWorkerQueueRepository queue;
    private final RunWorkspacePaths paths;
    private final ProcessExecutionPort processes;

    Identity requireLocalWorker() {
        return localRegistration().registration().identity();
    }

    private Entry localRegistration() {
        var local = localWorkers.getIfAvailable();
        if (local == null || !local.acceptsWork()) {
            throw unavailable();
        }
        return requireReadyRegistration(local.identity());
    }

    Identity sourceOwner(UUID sourceRunId) {
        return sourceRegistration(sourceRunId).registration().identity();
    }

    void lockOwner(Identity identity) {
        if (!registry.lockCurrentIncarnation(identity)) {
            throw unavailable();
        }
        requireReadyRegistration(identity);
    }

    Path workspace(RunEntity source) throws IOException {
        var registered = sourceRegistration(source.getId()).registration();
        var expected = paths.resolveRunWorkspaceRoot(registered.workspaceRoot(), source.getId());
        if (!expected.equals(paths.resolveRunWorkspaceRoot(source))) {
            throw new IOException("Source Run workspace does not match the registered worker");
        }
        requireCanonicalDirectory(expected);
        return expected;
    }

    private Entry sourceRegistration(UUID sourceRunId) {
        var entry = localRegistration();
        var workerId = entry.registration().identity().workerId();
        if (queue.findOwner(sourceRunId).filter(workerId::equals).isEmpty()) {
            throw unavailable();
        }
        return entry;
    }

    private Entry requireReadyRegistration(Identity identity) {
        return registry.findByWorkerId(identity.workerId())
                .filter(row -> row.state() == State.READY && row.registration().identity().equals(identity))
                .orElseThrow(BenchmarkCaseOwnership::unavailable);
    }

    void requireCanonicalDirectory(Path path) throws IOException {
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) || !path.equals(path.toRealPath())) {
            throw new IOException("Source Run contains a missing or redirected directory: " + path.getFileName());
        }
    }

    String git(UUID sourceRunId, Path repo, String... arguments) throws IOException {
        var command = new ArrayList<>(List.of("git", "-C", repo.toString()));
        command.addAll(List.of(arguments));
        Path scratch = Files.createTempDirectory("hgsdlc-benchmark-git-");
        Path stdout = scratch.resolve("stdout");
        Path stderr = scratch.resolve("stderr");
        try {
            var result = processes.execute(new ProcessExecutionRequest(sourceRunId, command, repo,
                    Map.of("GIT_OPTIONAL_LOCKS", "0", "GIT_NO_LAZY_FETCH", "1"), 30,
                    stdout, stderr, false, 64 * 1024));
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
