package ru.hgd.sdlc.lab.control;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class LabRequestHistory {
    static final String HEADER = "X-Lab-Request-Id";
    private static final int CAPACITY = 100;
    private static final Pattern RUN = Pattern.compile("/api/runs/([0-9a-f-]{36})(?:/.*)?");
    private static final Pattern GATE = Pattern.compile("/api/(?:runtime/)?gates/([0-9a-f-]{36})(?:/.*)?");
    private final LinkedHashMap<UUID, Entry> entries = new LinkedHashMap<>();

    synchronized UUID begin(String worker, String method, String path, UUID key) {
        UUID id = UUID.randomUUID();
        entries.put(id, new Entry(id, worker, method, path, key, Instant.now(), null, resource(RUN, path),
                resource(GATE, path), null));
        if (entries.size() > CAPACITY) entries.pollFirstEntry();
        return id;
    }

    synchronized void dispatched(UUID id) {
        entries.computeIfPresent(id, (key, entry) -> new Entry(entry.id(), entry.ingressWorker(), entry.method(), entry.path(),
                entry.idempotencyKey(), entry.startedAt(), Instant.now(), entry.runId(), entry.gateId(), null));
    }

    synchronized void finish(UUID id, long durationMs, int status, boolean replied, String executor, UUID createdRun) {
        entries.computeIfPresent(id, (key, entry) -> new Entry(entry.id(), entry.ingressWorker(), entry.method(), entry.path(),
                entry.idempotencyKey(), entry.startedAt(), entry.dispatchedAt(), createdRun == null ? entry.runId() : createdRun,
                entry.gateId(), new Result(status, durationMs, Instant.now(), replied, executor)));
    }

    synchronized List<Entry> recent() {
        return List.copyOf(entries.reversed().values());
    }

    synchronized void clear() {
        entries.clear();
    }

    synchronized Optional<Entry> find(UUID id) {
        return Optional.ofNullable(entries.get(id));
    }

    private static UUID resource(Pattern pattern, String path) {
        var matcher = pattern.matcher(path);
        if (!matcher.matches()) return null;
        try {
            return UUID.fromString(matcher.group(1));
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    public record Entry(UUID id, String ingressWorker, String method, String path, UUID idempotencyKey, Instant startedAt,
                        Instant dispatchedAt, UUID runId, UUID gateId, Result result) {}

    public record Result(int status, long durationMs, Instant finishedAt, boolean workerReplied, String executedBy) {}
}
