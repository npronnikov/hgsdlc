package ru.hgd.sdlc.lab.runtime;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/** Live workspace requests reuse the normal authenticated API on the assigned worker. */
@Component
@Order(Ordered.LOWEST_PRECEDENCE - 20)
public class OwnerWorkspaceRoutingFilter extends OncePerRequestFilter {
    private static final Pattern RUN = Pattern.compile("/api/runs/([0-9a-f-]{36})/(?:file(?:/raw)?|tree|diff|changes|retry|resume|recover|publish/retry|artifacts/[0-9a-f-]{36}/content)");
    private static final Pattern GATE = Pattern.compile("/api/(?:runtime/)?gates/([0-9a-f-]{36})/(?:changes|diff|takeover/.*|start-review|review-decision|review-comments(?:/.*)?|ask(?:/stream)?)");
    private static final String FORWARD_HEADER = "X-Lab-Routed-By";
    private static final String TRACE_HEADER = "X-Lab-Request-Id";
    private final JdbcTemplate db;
    private final WorkerRegistryService registry;
    private final RunWorkerApplicationService workers;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(750)).build();

    public OwnerWorkspaceRoutingFilter(JdbcTemplate db, WorkerRegistryService registry, RunWorkerApplicationService workers) {
        this.db = db;
        this.registry = registry;
        this.workers = workers;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        var run = RUN.matcher(path);
        var gate = GATE.matcher(path);
        List<String> assigned;
        if (run.matches()) assigned = db.queryForList("SELECT worker_id FROM runs WHERE id=?", String.class, UUID.fromString(run.group(1)));
        else if (gate.matches()) assigned = db.queryForList("""
                SELECT r.worker_id FROM runs r JOIN gate_instances g ON g.run_id=r.id WHERE g.id=?
                """, String.class, UUID.fromString(gate.group(1)));
        else assigned = List.of();
        String owner = assigned.isEmpty() ? null : assigned.getFirst();
        if (owner == null || owner.equals(registry.workerId())) {
            String trace = request.getHeader(TRACE_HEADER);
            if (trace != null) {
                response.setHeader(TRACE_HEADER, trace);
                response.setHeader("X-Lab-Executed-By", registry.workerId());
            }
            chain.doFilter(request, response);
            return;
        }
        URI endpoint = workers.endpoint(owner);
        if (endpoint == null || request.getHeader(FORWARD_HEADER) != null) {
            response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Assigned worker is unavailable");
            return;
        }
        var target = HttpRequest.newBuilder(endpoint.resolve(path + (request.getQueryString() == null ? "" : "?" + request.getQueryString())))
                .timeout(Duration.ofSeconds(25)).header(FORWARD_HEADER, registry.workerId());
        for (String name : List.of("Authorization", "Content-Type", "Idempotency-Key", TRACE_HEADER)) {
            String header = request.getHeader(name);
            if (header != null) target.header(name, header);
        }
        try {
            byte[] body = request.getInputStream().readAllBytes();
            var reply = http.send(target.method(request.getMethod(), HttpRequest.BodyPublishers.ofByteArray(body)).build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            response.setStatus(reply.statusCode());
            reply.headers().firstValue("Content-Type").ifPresent(response::setContentType);
            response.setHeader("X-Lab-Executed-By", owner);
            try (var stream = reply.body()) { stream.transferTo(response.getOutputStream()); }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Owner request interrupted");
        } catch (java.net.ConnectException | java.net.http.HttpTimeoutException offline) {
            response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Assigned worker did not answer");
        }
    }
}
