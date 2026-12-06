package ru.hgd.sdlc.lab.runtime;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

/** Live workspace requests reuse the normal authenticated API on the assigned worker. */
@Component
@Order(Ordered.LOWEST_PRECEDENCE - 20)
public class OwnerWorkspaceRoutingFilter extends OncePerRequestFilter {
    private static final String FORWARD_HEADER = "X-Lab-Routed-By";
    private static final String TRACE_HEADER = "X-Lab-Request-Id";
    private final OwnerRequestResolver owners;
    private final WorkerRegistryService registry;
    private final RunWorkerApplicationService workers;
    private final ClusterRoleService roles;
    private final OperationHttpAdapter operations;
    private final com.fasterxml.jackson.databind.ObjectMapper json;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(750)).build();

    public OwnerWorkspaceRoutingFilter(OwnerRequestResolver owners, WorkerRegistryService registry,
                                       RunWorkerApplicationService workers, ClusterRoleService roles, OperationHttpAdapter operations,
                                       com.fasterxml.jackson.databind.ObjectMapper json) {
        this.owners = owners;
        this.registry = registry;
        this.workers = workers;
        this.roles = roles;
        this.operations = operations;
        this.json = json;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        var operation = operations.match(request.getMethod(), path);
        byte[] body = request.getMethod().equals("POST") && (operation != null || path.startsWith("/api/assistant/conversations/")
                || path.matches("/api/(?:flows|skills|subagents)/[^/]+/save") || path.startsWith("/api/benchmark/"))
                ? request.getInputStream().readAllBytes() : new byte[0];
        HttpServletRequest replayable = body.length == 0 ? request : new BodyRequest(request, body);
        OwnerRequestResolver.Assignment assigned;
        try {
            if (operation != null) {
                var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
                if (auth == null || !(auth.getPrincipal() instanceof ru.hgd.sdlc.domain.auth.User actor)) {
                    response.sendError(401,"Authentication is required"); return;
                }
                response.setHeader("X-Lab-Operation",operation.name());
                response.setHeader("X-Lab-Policy",operation.policy().name());
                var receipt = operations.enter(operation,replayable,body,actor);
                if (receipt != null) {
                    response.setStatus(receipt.status());
                    response.setContentType("application/json");
                    response.setHeader("X-Lab-Executed-By",registry.workerId());
                    response.setHeader("X-Lab-Receipt","replayed");
                    json.writeValue(response.getOutputStream(),ru.hgd.sdlc.adapters.rest.ApiResponse.ok(receipt.body()));
                    return;
                }
            }
            assigned = owners.resolve(replayable, body);
        }
        catch (com.fasterxml.jackson.core.JsonProcessingException malformed) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Invalid assistant JSON body");
            return;
        }
        catch (ru.hgd.sdlc.domain.shared.ValidationException invalid) {
            response.sendError(400,invalid.getMessage()); return;
        }
        catch (ru.hgd.sdlc.domain.shared.NotFoundException missing) {
            response.sendError(404,missing.getMessage()); return;
        }
        catch (ru.hgd.sdlc.domain.shared.ConflictException conflict) {
            response.sendError(HttpServletResponse.SC_CONFLICT, conflict.getMessage());
            return;
        }
        catch (ru.hgd.sdlc.domain.shared.ForbiddenException forbidden) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN, forbidden.getMessage());
            return;
        }
        catch (org.springframework.web.server.ResponseStatusException unavailable) {
            response.sendError(unavailable.getStatusCode().value(), unavailable.getReason());
            return;
        }
        String owner = assigned == null ? null : assigned.workerId();
        String forwarded = request.getHeader("X-Lab-Assignment");
        if (forwarded != null && (assigned == null || !forwarded.equals(assigned.token()))) {
            response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Owner assignment or incarnation changed");
            return;
        }
        if (owner == null || owner.equals(registry.workerId())) {
            if (owner != null && (!registry.isReady() || !registry.incarnation().equals(assigned.incarnation()))) {
                response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Assigned worker is recovering");
                return;
            }
            String trace = request.getHeader(TRACE_HEADER);
            if (trace != null) {
                response.setHeader(TRACE_HEADER, trace);
                response.setHeader("X-Lab-Executed-By", registry.workerId());
            }
            if (assigned != null && assigned.scopeKey().equals("catalog")) {
                try (var guard = roles.enterCatalogOperation()) { chain.doFilter(replayable, response); }
            } else chain.doFilter(replayable, response);
            return;
        }
        URI endpoint = workers.endpoint(owner);
        if (endpoint == null || request.getHeader(FORWARD_HEADER) != null) {
            response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Assigned worker is unavailable");
            return;
        }
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Owner HTTP delivery cannot hold an admission transaction");
        }
        var target = HttpRequest.newBuilder(endpoint.resolve(path + (request.getQueryString() == null ? "" : "?" + request.getQueryString())))
                .timeout(Duration.ofMinutes(10)).header(FORWARD_HEADER, registry.workerId())
                .header("X-Lab-Assignment", assigned.token());
        for (String name : List.of("Authorization", "Content-Type", "Accept", "Idempotency-Key", TRACE_HEADER)) {
            String header = request.getHeader(name);
            if (header != null) target.header(name, header);
        }
        try {
            if (body.length == 0) body = request.getInputStream().readAllBytes();
            var reply = http.send(target.method(request.getMethod(), HttpRequest.BodyPublishers.ofByteArray(body)).build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            response.setStatus(reply.statusCode());
            reply.headers().firstValue("Content-Type").ifPresent(response::setContentType);
            response.setHeader("X-Lab-Executed-By", owner);
            try (var stream = reply.body()) {
                byte[] chunk = new byte[8192];
                int count;
                while ((count = stream.read(chunk)) >= 0) {
                    response.getOutputStream().write(chunk, 0, count);
                    response.getOutputStream().flush();
                }
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Owner request interrupted");
        } catch (java.net.ConnectException | java.net.http.HttpTimeoutException offline) {
            response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE, "Assigned worker did not answer");
        }
    }

    private static final class BodyRequest extends jakarta.servlet.http.HttpServletRequestWrapper {
        private final byte[] body;
        private BodyRequest(HttpServletRequest request, byte[] body) { super(request); this.body = body; }
        @Override public jakarta.servlet.ServletInputStream getInputStream() {
            var input = new java.io.ByteArrayInputStream(body);
            return new jakarta.servlet.ServletInputStream() {
                public int read() { return input.read(); }
                public int read(byte[] b, int off, int len) { return input.read(b, off, len); }
                public boolean isFinished() { return input.available() == 0; }
                public boolean isReady() { return true; }
                public void setReadListener(jakarta.servlet.ReadListener listener) { throw new UnsupportedOperationException(); }
            };
        }
        @Override public java.io.BufferedReader getReader() {
            return new java.io.BufferedReader(new java.io.InputStreamReader(getInputStream(), java.nio.charset.StandardCharsets.UTF_8));
        }
    }
}
