package ru.hgd.sdlc.lab.control;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Control API errors are handled locally by invalid() for IllegalArgumentException (HTTP 400).
 * Other unhandled I/O/database errors reach Spring Boot's HTTP 500 response.
 * The ingress proxy retains the worker's response status/body and translates transport failures to HTTP 503.
 */
@RestController
@RequestMapping("/lab")
public class LabControlControllerAdapter {
    private static final Pattern API = Pattern.compile(
                "/api/(?:worker|projects/[0-9a-f-]{36}/runs"
            + "|flows/[a-zA-Z0-9_-]+(?:/save)?"
            + "|runs(?:/[0-9a-f-]{36}(?:/(?:wake|cancel|retry|recover|publish/retry|tree|file(?:/raw)?|gates(?:/current)?|artifacts(?:/[0-9a-f-]{36}/content)?))?)?"
            + "|gates/[0-9a-f-]{36}(?:/(?:answer|submit-input|approve|request-rework))?"
            + "|runtime/gates/[0-9a-f-]{36}/(?:approve|request-rework|start-review|review|review-decision|review-comments(?:/[0-9a-f-]{36}/replies)?))");
    private static final Pattern BARRIER = Pattern.compile("/api/lab/internal/barriers/[A-Z_]+");
    private static final Pattern WORKSPACE_FILE = Pattern.compile("/api/runs/[0-9a-f-]{36}/file");
    private final LabSupervisorAdapter supervisor;
    private final ObservationReaderAdapter observations;
    private final RunTraceReaderAdapter trace;
    private final LabRequestHistory requests;
    private final RestClient client;
    private final ObjectMapper json;

    public LabControlControllerAdapter(LabSupervisorAdapter supervisor, ObservationReaderAdapter observations,
                                       RunTraceReaderAdapter trace, LabRequestHistory requests, ObjectMapper json) {
        this.supervisor = supervisor;
        this.observations = observations;
        this.trace = trace;
        this.requests = requests;
        this.json = json;
        var backend = new JdkClientHttpRequestFactory(java.net.http.HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(1)).build());
        backend.setReadTimeout(Duration.ofSeconds(3));
        client = RestClient.builder().requestFactory(backend).build();
    }

    /** Database failures reach Spring Boot as HTTP 500. Process inspection does not change worker state. */
    @GetMapping("/nodes")
    LabNodesResponse nodes() {
        var processes = supervisor.workerIds().stream()
                .map(id -> json.convertValue(supervisor.state(id), WorkerProcessResponse.class)).toList();
        return new LabNodesResponse(processes, observations.workers());
    }

    /** Before schema creation this returns an empty list. Database errors become HTTP 500. */
    @GetMapping("/projects")
    List<Map<String, Object>> projects() { return observations.projects(); }

    /** A missing Run has empty row lists. Failure rolls back the read transaction and becomes HTTP 500. */
    @GetMapping("/runs/{id}/observations")
    Map<String, ?> observe(@PathVariable("id") UUID id) { return observations.run(id); }

    /** Returns an empty list before schema creation. Database errors become HTTP 500. */
    @GetMapping("/trace/runs")
    List<Map<String, Object>> traceRuns() { return trace.runs(); }

    /** A missing Run has no events. Database errors reach the default HTTP 500 response. */
    @GetMapping("/runs/{id}/trace")
    List<Map<String, Object>> trace(@PathVariable("id") UUID id) { return trace.events(id); }

    /** A missing event returns HTTP 404. An invalid stored snapshot or database failure becomes HTTP 500. */
    @GetMapping("/runs/{id}/trace/{seq}")
    ResponseEntity<JsonNode> traceStep(@PathVariable("id") UUID id, @PathVariable("seq") long seq) {
        return ResponseEntity.of(trace.snapshot(id, seq));
    }

    @GetMapping("/requests")
    List<LabRequestHistory.Entry> requests() { return requests.recent(); }

    @GetMapping("/requests/{id}")
    ResponseEntity<ObservationReaderAdapter.RequestObservation> requestTrace(@PathVariable("id") UUID id) {
        return ResponseEntity.of(requests.find(id).map(observations::request));
    }

    @GetMapping("/db/activity")
    List<Map<String, Object>> databaseActivity(@RequestParam(name = "run", required = false) UUID run) {
        return trace.recentChanges(run);
    }

    @PostMapping(value = "/nodes/start", consumes = MediaType.APPLICATION_JSON_VALUE)
    WorkerProcessResponse start(@RequestBody NodeRequest input) throws IOException {
        supervisor.start(input.worker());
        return json.convertValue(supervisor.state(input.worker()), WorkerProcessResponse.class);
    }

    /**
     * Unknown worker names become HTTP 400 through invalid(). I/O/interruption reaches HTTP 500.
     * Restart stops the old process before launch, so launch failure can leave the worker stopped.
     */
    @PostMapping(value = "/nodes/restart", consumes = MediaType.APPLICATION_JSON_VALUE)
    WorkerProcessResponse restart(@RequestBody NodeRequest input) throws IOException, InterruptedException {
        supervisor.restart(input.worker(), input.crash());
        return json.convertValue(supervisor.state(input.worker()), WorkerProcessResponse.class);
    }

    /** Unknown workers become HTTP 400. A timeout/interruption becomes HTTP 500 after stop was requested. */
    @PostMapping(value = "/nodes/stop", consumes = MediaType.APPLICATION_JSON_VALUE)
    WorkerProcessResponse stop(@RequestBody NodeRequest input) throws IOException, InterruptedException {
        supervisor.stop(input.worker(), input.crash());
        return json.convertValue(supervisor.state(input.worker()), WorkerProcessResponse.class);
    }

    /**
     * Invalid route/verb/worker reaches invalid() as HTTP 400. The worker's HTTP body/status passes through.
     * An unavailable worker or transport error returns HTTP 503 with ErrorResponse.
     * The response may be lost after a command committed, so clients retry with the same idempotency key.
     */
    @PostMapping(value = "/request", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<?> request(@RequestBody Ingress input) {
        boolean internal = BARRIER.matcher(input.path()).matches();
        if (!internal && !API.matcher(input.path()).matches()) throw new IllegalArgumentException("Unknown API route");
        String verb = input.method();
        if (!List.of("GET", "POST").contains(verb) && !(internal && "DELETE".equals(verb))
                && !("PUT".equals(verb) && WORKSPACE_FILE.matcher(input.path()).matches())) {
            throw new IllegalArgumentException("Invalid HTTP method");
        }
        boolean tracked = input.trace() || !"GET".equals(verb);
        UUID traceId = tracked ? requests.begin(input.worker(), verb, input.path(), input.key()) : null;
        long start = System.nanoTime();
        try {
            ResponseEntity<?> result = forward(input, internal, traceId);
            if (!tracked) return result;
            boolean replied = result.getHeaders().getFirst("X-Lab-Ingress") != null;
            requests.finish(traceId, elapsed(start), result.getStatusCode().value(), replied,
                    result.getHeaders().getFirst("X-Lab-Executed-By"), createdRun(input, result));
            HttpHeaders headers = new HttpHeaders();
            headers.putAll(result.getHeaders());
            headers.set(LabRequestHistory.HEADER, traceId.toString());
            return new ResponseEntity<>(result.getBody(), headers, result.getStatusCode());
        } catch (RuntimeException failure) {
            if (tracked) requests.finish(traceId, elapsed(start), failure instanceof IllegalArgumentException ? 400 : 500,
                    false, null, null);
            throw failure;
        }
    }

    private ResponseEntity<?> forward(Ingress input, boolean internal, UUID traceId) {
        URI address = supervisor.address(input.worker());
        if (address == null) return ResponseEntity.status(503).body(new ErrorResponse("Worker is unavailable"));
        var uri = UriComponentsBuilder.fromUri(address.resolve(input.path()));
        Map<String, String> parameters = new LinkedHashMap<>();
        if (input.query() != null) parameters.putAll(input.query());
        if (input.file() != null) parameters.put("path", input.file());
        var values = new ArrayList<String>();
        parameters.forEach((name, value) -> {
            int index = values.size();
            uri.queryParam("{" + index + "}", "{" + (index + 1) + "}");
            values.add(name);
            values.add(value);
        });
        URI target = uri.encode().buildAndExpand(values.toArray()).toUri();
        try {
            var request = client.method(HttpMethod.valueOf(input.method())).uri(target);
            if (internal) request.header("X-Lab-Worker-Secret", supervisor.internalToken());
            else request.header(HttpHeaders.AUTHORIZATION, "Bearer " + supervisor.token(address));
            if (input.key() != null) request.header("Idempotency-Key", input.key().toString());
            if (traceId != null) request.header(LabRequestHistory.HEADER, traceId.toString());
            if (input.body() != null) request.contentType(MediaType.APPLICATION_JSON).body(input.body());
            if (traceId != null) requests.dispatched(traceId);
            return request.exchange((sent, reply) -> {
                HttpHeaders headers = new HttpHeaders();
                MediaType type = reply.getHeaders().getContentType();
                if (type != null && (MediaType.APPLICATION_JSON.isCompatibleWith(type)
                        || MediaType.APPLICATION_OCTET_STREAM.isCompatibleWith(type))) headers.setContentType(type);
                headers.set("X-Lab-Ingress", input.worker());
                String executedBy = reply.getHeaders().getFirst("X-Lab-Executed-By");
                if (executedBy != null) headers.set("X-Lab-Executed-By", executedBy);
                byte[] body = reply.getBody().readAllBytes();
                return new ResponseEntity<>(body.length == 0 && type == null ? null : body, headers, reply.getStatusCode());
            });
        } catch (RestClientException failure) {
            return ResponseEntity.status(503).body(new ErrorResponse("Worker did not respond"));
        }
    }

    private UUID createdRun(Ingress input, ResponseEntity<?> response) {
        if (!"POST".equals(input.method()) || !input.path().startsWith("/api/projects/")
                || !response.getStatusCode().is2xxSuccessful() || !(response.getBody() instanceof byte[] body)) return null;
        try {
            JsonNode result = json.readTree(body);
            return UUID.fromString(result.path("data").path("run_id").asText(result.path("run_id").asText()));
        } catch (IOException | IllegalArgumentException invalid) {
            return null;
        }
    }

    private static long elapsed(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    /** Returns HTTP 400 with the control API validation message in error. */
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ErrorResponse> invalid(IllegalArgumentException failure) {
        return ResponseEntity.badRequest().body(new ErrorResponse(failure.getMessage()));
    }

    public record NodeRequest(String worker, boolean crash) {}
    public record Ingress(String worker, String method, String path, String file, String actor, UUID key, JsonNode body,
                          Map<String, String> query, boolean trace) {}
    public record LabNodesResponse(List<WorkerProcessResponse> processes, List<Map<String, Object>> registry) {}
    public record WorkerProcessResponse(String workerId, boolean alive, long pid) {}
    public record ErrorResponse(String error) {}
}
