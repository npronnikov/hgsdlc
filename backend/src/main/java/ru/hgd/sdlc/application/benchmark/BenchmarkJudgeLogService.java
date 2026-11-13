package ru.hgd.sdlc.application.benchmark;

import lombok.RequiredArgsConstructor;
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
@RequiredArgsConstructor
public class BenchmarkJudgeLogService {
    private static final int CHUNK_SIZE = 128 * 1024;
    private final JdbcTemplate jdbc;

    public record LogChunk(String content, long offset, long size, boolean running) {}
    private record Location(String root, int attempt, String status) {}

    public LogChunk read(UUID runId, UUID caseId, UUID evaluationId, String source, long offset) {
        if (!"stdout".equals(source) && !"stderr".equals(source)) {
            throw new ValidationException("Judge log source must be stdout or stderr");
        }
        if (offset < 0) throw new ValidationException("Judge log offset must be non-negative");
        List<Location> locations = jdbc.query("""
                SELECT evidence.root_path, evaluation.attempt_no, evaluation.status
                FROM benchmark_evaluations evaluation
                JOIN benchmark_run_cases run_case ON run_case.id=evaluation.run_case_id
                JOIN benchmark_case_evidence evidence ON evidence.run_case_id=run_case.id
                WHERE run_case.benchmark_run_id=? AND run_case.id=? AND evaluation.id=?
                """, (rs, row) -> new Location(rs.getString(1), rs.getInt(2), rs.getString(3)),
                runId, caseId, evaluationId);
        if (locations.isEmpty()) throw new NotFoundException("Judge evaluation not found: " + evaluationId);
        Location location = locations.getFirst();
        boolean running = "RUNNING".equals(location.status());
        Path root = Path.of(location.root()).toAbsolutePath().normalize();
        Path judge = root.resolve("judge");
        Path log = judge.resolve("attempt-" + location.attempt() + "." + source + ".log");
        if (Files.isSymbolicLink(root) || Files.isSymbolicLink(judge) || Files.isSymbolicLink(log)) {
            throw new ValidationException("Judge log path contains a symbolic link");
        }
        if (!Files.isRegularFile(log, LinkOption.NOFOLLOW_LINKS)) return new LogChunk("", 0, 0, running);
        try (FileChannel channel = FileChannel.open(log, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long size = channel.size();
            long start = Math.min(offset, size);
            ByteBuffer buffer = ByteBuffer.allocate((int) Math.min(CHUNK_SIZE, size - start));
            channel.position(start);
            int read = channel.read(buffer);
            if (read <= 0) return new LogChunk("", start, size, running);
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
            return new LogChunk(new String(bytes, 0, consumed, StandardCharsets.UTF_8), start + consumed, size, running);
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
