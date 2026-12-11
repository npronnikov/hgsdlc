package ru.hgd.sdlc.application.benchmark;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.auth.User;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.UUID;

@Service
public class BenchmarkJudgeLogService {
    private static final int CHUNK_SIZE = 128 * 1024;
    private final JdbcTemplate jdbc;

    private final ObjectProvider<BenchmarkJudgeLogReader> remote;
    private final ObjectProvider<WorkerRegistrationSession> localWorkers;
    private final WorkerRegistryRepository registry;
    private final AuthorizationService authorization;

    @Value(WorkerExecutionMode.V2_EXPRESSION)
    private boolean ownerSchemaEnabled;

    @Autowired
    public BenchmarkJudgeLogService(JdbcTemplate jdbc, ObjectProvider<BenchmarkJudgeLogReader> remote,
            ObjectProvider<WorkerRegistrationSession> localWorkers, WorkerRegistryRepository registry,
            AuthorizationService authorization) {
        this.jdbc = jdbc;
        this.remote = remote;
        this.localWorkers = localWorkers;
        this.registry = registry;
        this.authorization = authorization;
    }

    public BenchmarkJudgeLogService(JdbcTemplate jdbc) {
        this(jdbc, null, null, null, null);
    }

    private record Location(String root, int attempt, String status, String workerId, int ordinal, UUID projectId) {}

    public BenchmarkJudgeLogChunk read(UUID runId, UUID caseId, UUID evaluationId, String source, long offset) {
        return read(runId, caseId, evaluationId, source, offset, null);
    }

    public BenchmarkJudgeLogChunk read(UUID runId, UUID caseId, UUID evaluationId, String source, long offset,
            String callerCredential) {
        validate(source, offset);
        var location = locate(runId, caseId, evaluationId);
        if (!ownerSchemaEnabled) {
            return readFile(Path.of(location.root()).toAbsolutePath().normalize(), location, source, offset);
        }
        var remoteReader = remote.getIfAvailable();
        if (remoteReader != null) {
            return remoteReader.readLog(location.workerId(), runId, caseId, evaluationId, source, offset, callerCredential);
        }
        var local = localWorkers.getIfAvailable();
        if (local == null) {
            throw unavailable();
        }
        return readOwnedFile(runId, local.identity(), location, source, offset);
    }

    public BenchmarkJudgeLogChunk readOwned(UUID runId, UUID caseId, UUID evaluationId, String source, long offset,
            Identity expectedOwner, User actor) {
        validate(source, offset);
        var location = locate(runId, caseId, evaluationId);
        authorization.requireProjectView(location.projectId(), actor);
        return readOwnedFile(runId, expectedOwner, location, source, offset);
    }

    private BenchmarkJudgeLogChunk readOwnedFile(UUID runId, Identity identity, Location location, String source, long offset) {
        var local = localWorkers.getIfAvailable();
        if (local == null || !identity.equals(local.identity()) || !identity.workerId().equals(location.workerId())
                || !local.canAccessOwnedWorkspace()) {
            throw unavailable();
        }
        var worker = registry.findByWorkerId(location.workerId())
                .filter(row -> row.registration().identity().equals(identity))
                .filter(row -> row.state() == State.READY || row.state() == State.DRAINING)
                .orElseThrow(BenchmarkJudgeLogService::unavailable);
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

    private Location locate(UUID runId, UUID caseId, UUID evaluationId) {
        String ownedFields = ownerSchemaEnabled ? ", run_case.worker_id, run_case.ordinal, benchmark.project_id" : "";
        String ownedJoin = ownerSchemaEnabled ? "JOIN benchmark_runs benchmark ON benchmark.id=run_case.benchmark_run_id" : "";
        List<Location> locations = jdbc.query("""
                SELECT evidence.root_path, evaluation.attempt_no, evaluation.status%s
                FROM benchmark_evaluations evaluation
                JOIN benchmark_run_cases run_case ON run_case.id=evaluation.run_case_id
                JOIN benchmark_case_evidence evidence ON evidence.run_case_id=run_case.id
                %s
                WHERE run_case.benchmark_run_id=? AND run_case.id=? AND evaluation.id=?
                """.formatted(ownedFields, ownedJoin), (rs, row) -> new Location(rs.getString(1), rs.getInt(2), rs.getString(3),
                ownerSchemaEnabled ? rs.getString(4) : null, ownerSchemaEnabled ? rs.getInt(5) : 0,
                ownerSchemaEnabled ? rs.getObject(6, UUID.class) : null), runId, caseId, evaluationId);
        if (locations.isEmpty()) throw new NotFoundException("Judge evaluation not found: " + evaluationId);
        return locations.getFirst();
    }

    private static void validate(String source, long offset) {
        if (!"stdout".equals(source) && !"stderr".equals(source)) {
            throw new ValidationException("Judge log source must be stdout or stderr");
        }
        if (offset < 0) throw new ValidationException("Judge log offset must be non-negative");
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
