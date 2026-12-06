package ru.hgd.sdlc.lab.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.UUID;
import java.util.regex.Pattern;

/** Resolves live I/O from persisted Run assignment; DB-only history stays on ingress. */
@Service
public class OwnerRequestResolver {
    private static final String ID = "([0-9a-fA-F-]{36})";
    private static final Pattern ASSISTANT = Pattern.compile("/api/assistant/conversations/" + ID + "(?:/chat(?:/stream|/models)?)?");
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final ConversationOwnershipService conversations;
    private final ClusterRoleService roles;
    private final WorkerRegistryService registry;
    private final BenchmarkOwnerAccess benchmarkOwners;
    private final OperationHttpAdapter operations;

    public OwnerRequestResolver(JdbcTemplate db, ObjectMapper json, ConversationOwnershipService conversations,
                                ClusterRoleService roles, WorkerRegistryService registry, BenchmarkOwnerAccess benchmarkOwners, OperationHttpAdapter operations) {
        this.db = db;
        this.json = json;
        this.conversations = conversations;
        this.roles = roles;
        this.registry = registry;
        this.benchmarkOwners = benchmarkOwners;
        this.operations = operations;
    }

    public record Assignment(String scopeKey, String workerId, long version, UUID incarnation) {
        String token() { return scopeKey + ":" + version + ":" + incarnation; }
    }

    public Assignment resolve(HttpServletRequest request, byte[] body) throws IOException {
        String path = request.getRequestURI();
        var operation = operations.match(request.getMethod(),path);
        if (operation != null) {
            if (operation.policy() != OperationGateway.Policy.OWNER_IO) return null;
            return assignment(operation.target() == OperationHttpAdapter.Target.GATE
                    ? gateRun(operation.targetId()) : operation.targetId());
        }
        var health = Pattern.compile("/api/benchmark/baskets/" + ID + "/cases/" + ID + "/health").matcher(path);
        if (health.matches()) return assignment(UUID.fromString(health.group(2)));
        if (path.matches("/api/benchmark/baskets/" + ID + "/cases") && request.getMethod().equals("POST") && body.length > 0) {
            return assignment(parse(json.readTree(body).path("sourceRunId").asText()));
        }
        var benchmarkCase = Pattern.compile("/api/benchmark/runs/" + ID + "/cases/" + ID + "(?:/.*)?").matcher(path);
        if (benchmarkCase.matches()) {
            UUID caseId = UUID.fromString(benchmarkCase.group(2));
            String worker = benchmarkOwners.ownerOfCase(caseId);
            if (worker != null) return workerAssignment("benchmark-case:" + caseId, worker, 1);
        }
        if (path.matches("/api/runtime/(?:server-state(?:/.*)?|workspace-cleanup|acp/processes)")
                || path.equals("/api/app-logs/stream")) {
            String selected = request.getParameter("worker_id");
            return workerAssignment("worker:" + (selected == null ? registry.workerId() : selected),
                    selected == null ? registry.workerId() : selected, 0);
        }
        if (catalogOperation(path, request.getMethod(), body)) return workerAssignment("catalog", roles.catalogOwner(), 1);
        var assistant = ASSISTANT.matcher(path);
        if (!assistant.matches() || (!path.contains("/chat") && !request.getMethod().equals("DELETE"))) return null;
        var keys = db.queryForList("SELECT context_key FROM assistant_conversations WHERE id=? AND deleted_at IS NULL",
                String.class, UUID.fromString(assistant.group(1)));
        if (keys.isEmpty()) return null;
        UUID saved = keys.isEmpty() ? null : contextRun(keys.getFirst());
        var requested = new LinkedHashSet<UUID>();
        if (body.length > 0) {
            JsonNode turn = json.readTree(body);
            for (JsonNode entity : turn == null ? json.createArrayNode() : turn.path("entity_ids")) {
                UUID id = parse(entity.path("id").asText());
                if (id == null) continue;
                UUID resolved = switch (entity.path("type").asText().toUpperCase(java.util.Locale.ROOT)) {
                    case "RUN" -> id;
                    case "GATE" -> gateRun(id);
                    default -> null;
                };
                if (resolved != null) requested.add(resolved);
            }
        }
        if (saved != null) {
            if (requested.stream().anyMatch(id -> !id.equals(saved))) throw new ConflictException("Assistant Run context differs from its saved conversation");
        }
        if (requested.size() > 1) throw new ConflictException("A live assistant turn must use one Run context");
        UUID effective = saved != null ? saved : requested.isEmpty() ? null : requested.iterator().next();
        Assignment runOwner = assignment(effective);
        if (effective != null && runOwner == null) throw new ConflictException("Assistant Run is unavailable");
        var authentication = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof ru.hgd.sdlc.domain.auth.User actor)) {
            throw new ru.hgd.sdlc.domain.shared.ForbiddenException("Authenticated conversation owner is required");
        }
        UUID conversationId = UUID.fromString(assistant.group(1));
        String worker = conversations.owner(conversationId, actor.getId(), effective, runOwner == null ? null : runOwner.workerId(),
                !request.getMethod().equals("DELETE"));
        return worker == null ? null : workerAssignment("conversation:" + conversationId, worker, 1);
    }

    private boolean catalogOperation(String path, String method, byte[] body) throws IOException {
        if (path.equals("/api/settings/catalog/repair")) return true;
        if (!method.equals("GET") && path.startsWith("/api/publications/")) return true;
        if (!path.matches("/api/(?:flows|skills|subagents)/.*")) return false;
        if (path.endsWith("/validate")) return false;
        if (path.endsWith("/save")) {
            JsonNode command = body.length == 0 ? json.createObjectNode() : json.readTree(body);
            return command.path("publish").asBoolean() || command.path("release").asBoolean();
        }
        if (!method.equals("GET")) return true;
        if (path.matches("/api/(?:flows|skills|subagents)/(?:query|tags|pending-publication|templates)")) return false;
        return path.matches("/api/(?:flows|skills|subagents)/[^/]+(?:/versions/[^/]+(?:/.*)?)?");
    }

    private UUID contextRun(String key) {
        if (key == null) return null;
        if (key.startsWith("run:")) return parse(key.substring(4));
        if (key.startsWith("gate:")) return gateRun(parse(key.substring(5)));
        return null;
    }

    private UUID gateRun(UUID gate) {
        if (gate == null) return null;
        return db.query("SELECT run_id FROM gate_instances WHERE id=?", (rs, row) -> rs.getObject(1, UUID.class), gate)
                .stream().findFirst().orElse(null);
    }

    private Assignment assignment(UUID run) {
        if (run == null) return null;
        return db.query("""
                SELECT r.worker_id,r.assignment_version,w.incarnation_id FROM runs r
                LEFT JOIN run_workers w ON w.worker_id=r.worker_id WHERE r.id=?
                """, (rs, row) -> new Assignment("run:" + run, rs.getString(1), rs.getLong(2), rs.getObject(3, UUID.class)), run)
                .stream().findFirst().orElse(null);
    }

    private Assignment workerAssignment(String scope, String worker, long version) {
        return db.query("SELECT incarnation_id FROM run_workers WHERE worker_id=?",
                (rs, row) -> new Assignment(scope, worker, version, rs.getObject(1, UUID.class)), worker)
                .stream().findFirst().orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "Assigned worker is not registered"));
    }

    private static UUID parse(String raw) {
        try { return UUID.fromString(raw); } catch (IllegalArgumentException invalid) { return null; }
    }
}
