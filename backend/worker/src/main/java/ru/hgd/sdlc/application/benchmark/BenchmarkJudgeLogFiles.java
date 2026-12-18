package ru.hgd.sdlc.application.benchmark;

import org.springframework.beans.factory.ObjectProvider;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeLogLookup.Location;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.WorkerRegistrationQueries;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.UUID;

public class BenchmarkJudgeLogFiles implements BenchmarkLocalJudgeLogReader, BenchmarkJudgeLogUseCase {
    private static final int CHUNK_SIZE = 128 * 1024;
    private final BenchmarkJudgeLogLookup lookup;
    private final ObjectProvider<WorkerRegistrationSession> localWorkers;
    private final WorkerRegistrationQueries registry;

    public BenchmarkJudgeLogFiles(BenchmarkJudgeLogLookup lookup, ObjectProvider<WorkerRegistrationSession> localWorkers,
            WorkerRegistrationQueries registry) {
        this.lookup = lookup;
        this.localWorkers = localWorkers;
        this.registry = registry;
    }

    @Override
    public BenchmarkJudgeLogChunk read(UUID runId, UUID caseId, UUID evaluationId, String source, long offset) {
        return readLocal(runId, lookup.locate(runId, caseId, evaluationId, source, offset), source, offset);
    }

    @Override
    public BenchmarkJudgeLogChunk readLocal(UUID runId, Location location, String source, long offset) {
        if (!lookup.ownerSchemaEnabled()) {
            return readFile(Path.of(location.root()).toAbsolutePath().normalize(), location, source, offset);
        }
        var local = localWorkers.getIfAvailable();
        if (local == null) {
            throw unavailable();
        }
        return readOwned(runId, location, local.identity(), source, offset);
    }

    public BenchmarkJudgeLogChunk readOwned(UUID runId, Location location, Identity identity, String source, long offset) {
        var local = localWorkers.getIfAvailable();
        if (local == null || !identity.equals(local.identity()) || !identity.workerId().equals(location.workerId())
                || !local.canAccessOwnedWorkspace()) {
            throw unavailable();
        }
        var worker = registry.findByWorkerId(location.workerId())
                .filter(row -> row.registration().identity().equals(identity))
                .filter(row -> row.state() == State.READY || row.state() == State.DRAINING)
                .orElseThrow(BenchmarkJudgeLogFiles::unavailable);
        try {
            Path root = BenchmarkJudgeWorkspace.caseRoot(worker.registration().workspaceRoot(), runId,
                    location.ordinal(), location.root());
            BenchmarkJudgeWorkspace.requireDirectory(root.resolve("judge"));
            if (!local.canAccessOwnedWorkspace()) {
                throw unavailable();
            }
            return readFile(root, location, source, offset);
        } catch (IOException invalid) {
            throw new ValidationException("Judge log directory is unavailable or redirected");
        }
    }

    private static RunWorkerUnavailableException unavailable() {
        return new RunWorkerUnavailableException("The assigned benchmark case worker is unavailable");
    }

    private BenchmarkJudgeLogChunk readFile(Path root, Location location, String source, long offset) {
        boolean running = "RUNNING".equals(location.status());
        Path judge = root.resolve("judge");
        Path log = judge.resolve("attempt-" + location.attempt() + "." + source + ".log");
        if (Files.isSymbolicLink(root) || Files.isSymbolicLink(judge) || Files.isSymbolicLink(log)) {
            throw new ValidationException("Judge log path contains a symbolic link");
        }
        if (!Files.isRegularFile(log, LinkOption.NOFOLLOW_LINKS)) return new BenchmarkJudgeLogChunk("", 0, 0, running);
        try (FileChannel channel = FileChannel.open(log, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long size = channel.size();
            long start = Math.min(offset, size);
            ByteBuffer buffer = ByteBuffer.allocate((int) Math.min(CHUNK_SIZE, size - start));
            channel.position(start);
            int read = channel.read(buffer);
            if (read <= 0) return new BenchmarkJudgeLogChunk("", start, size, running);
            byte[] bytes = buffer.array();
            int consumed = completeUtf8Length(bytes, read);
            if ("stdout".equals(source)) {
                for (int index = consumed - 1; index >= 0; index--) {
                    if (bytes[index] == '\n') {
                        consumed = index + 1;
                        break;
                    }
                }
            }
            return new BenchmarkJudgeLogChunk(new String(bytes, 0, consumed, StandardCharsets.UTF_8), start + consumed, size, running);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to read Judge log", ex);
        }
    }

    private static int completeUtf8Length(byte[] bytes, int length) {
        int lead = length - 1;
        while (lead >= 0 && (bytes[lead] & 0xc0) == 0x80) lead--;
        if (lead < 0) return length;
        int first = bytes[lead] & 0xff;
        int width = first < 0x80 ? 1 : first < 0xe0 ? 2 : first < 0xf0 ? 3 : 4;
        return length - lead >= width ? length : lead;
    }
}
