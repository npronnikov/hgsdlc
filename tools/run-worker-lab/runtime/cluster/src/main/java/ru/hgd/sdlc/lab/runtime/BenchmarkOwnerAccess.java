package ru.hgd.sdlc.lab.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import ru.hgd.sdlc.application.benchmark.BenchmarkBasketService;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Baseline ownership is reused by checks, background case work and candidate creation. */
@Service
public class BenchmarkOwnerAccess {
    private static final ThreadLocal<String> CANDIDATE_WORKER = new ThreadLocal<>();
    private final JdbcTemplate db;
    private final WorkerRegistryService registry;
    private final ObjectMapper json;
    private final String secret;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(750)).build();

    public BenchmarkOwnerAccess(JdbcTemplate db, WorkerRegistryService registry, ObjectMapper json,
                                 @Value("${lab.worker.secret}") String secret) {
        this.db = db;
        this.registry = registry;
        this.json = json;
        this.secret = secret;
    }

    public static String candidateWorker() { return CANDIDATE_WORKER.get(); }

    public boolean ownsSource(UUID run) {
        return registry.isReady() && registry.workerId().equals(ownerOfSource(run));
    }

    public boolean ownsCase(UUID caseId) {
        return registry.isReady() && registry.workerId().equals(ownerOfCase(caseId));
    }

    public String ownerOfSource(UUID run) {
        if (run == null) return null;
        return db.queryForList("SELECT worker_id FROM runs WHERE id=?", String.class, run).stream()
                .filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    public String ownerOfCase(UUID caseId) {
        return db.query("""
                SELECT coalesce(c.worker_id,s.worker_id,candidate.worker_id) FROM benchmark_run_cases c
                LEFT JOIN runs s ON s.id=c.source_run_id LEFT JOIN runs candidate ON candidate.id=c.candidate_run_id
                WHERE c.id=?
                """, (row, index) -> row.getString(1), caseId).stream().filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    public UUID createCandidate(String worker, java.util.function.Supplier<UUID> creation) {
        String old = CANDIDATE_WORKER.get();
        CANDIDATE_WORKER.set(worker);
        try { return creation.get(); }
        finally { if (old == null) CANDIDATE_WORKER.remove(); else CANDIDATE_WORKER.set(old); }
    }

    /** Null means the caller is already on the baseline owner and uses its normal implementation. */
    public BenchmarkBasketService.Health remoteHealth(RunEntity run, List<String> aliases) {
        String worker = run.getWorkerId();
        if (worker == null) throw unavailable("Baseline has no worker assignment");
        if (worker.equals(registry.workerId())) return null;
        String endpoint = db.queryForList("SELECT endpoint FROM run_workers WHERE worker_id=? AND ready", String.class, worker)
                .stream().findFirst().orElseThrow(() -> unavailable("Baseline owner is unavailable"));
        try {
            var request = HttpRequest.newBuilder(URI.create(endpoint).resolve("/api/lab/internal/benchmark/health"))
                    .timeout(Duration.ofMinutes(2)).header("X-Lab-Worker-Secret", secret)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("sourceRunId", run.getId(), "aliases", aliases)))).build();
            var response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) throw unavailable("Baseline owner did not complete its check");
            var body = json.readTree(response.body());
            return json.treeToValue(body.has("data") ? body.get("data") : body, BenchmarkBasketService.Health.class);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw unavailable("Baseline check interrupted");
        } catch (IOException transport) {
            throw unavailable("Baseline owner did not answer");
        }
    }

    private ResponseStatusException unavailable(String message) {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, message);
    }
}
