package ru.hgd.sdlc.adapters.rest.external;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import java.io.IOException;
import java.time.Instant;
import ru.hgd.sdlc.application.execution.service.GateArtifactSelection;
import ru.hgd.sdlc.application.execution.result.ArtifactDownload;
import ru.hgd.sdlc.domain.execution.GateKind;
import java.util.Base64;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.AuditView;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.port.in.RuntimeReadViews;
import ru.hgd.sdlc.application.execution.result.RunListFilter;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.execution.service.RunOwnerDataQueryService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateRunViews;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

public class ExternalRunQueryService {
    private static final int DETAIL_LIMIT = 25;
    private final ExternalApiAccess access;
    private final AuthorizationService authorization;
    private final RuntimeReadViews runtime;
    private final RunOwnerDataQueryService owner;
    private final ExternalGateRunViews checks;
    private final ObjectMapper mapper;
    private final GateArtifactSelection gateFiles;

    public ExternalRunQueryService(ExternalApiAccess access, AuthorizationService authorization, RuntimeReadViews runtime,
                                   RunOwnerDataQueryService owner, ExternalGateRunViews checks, ObjectMapper mapper,
                                   GateArtifactSelection gateFiles) {
        this.gateFiles = gateFiles;
        this.access = access;
        this.authorization = authorization;
        this.runtime = runtime;
        this.owner = owner;
        this.checks = checks;
        this.mapper = mapper;
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Summary(UUID runId, String status, Instant createdAt, String flowCanonicalName) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record SystemStatus(UUID runId, String status) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Snapshot(UUID runId, UUID projectId, String status, long resourceVersion, String currentNodeId,
                           CurrentGate currentGate, List<Attempt> attempts, List<Artifact> artifacts,
                           String nextAttemptsCursor, String nextArtifactsCursor, List<ExternalCheck> externalGates,
                           RunError error, boolean snapshotChanged) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record CurrentGate(UUID gateId, long gateVersion, String kind, String state, UUID nodeExecutionId,
                              Approval approval) {}

    public record Approval(List<GateFile> artifacts) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record GateFile(UUID artifactVersionId, String filename, Long sizeBytes) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Attempt(String nodeId, UUID nodeExecutionId, int attemptNo, String status, boolean currentLine,
                          Instant startedAt, Instant finishedAt) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Artifact(UUID artifactVersionId, UUID nodeExecutionId, String nodeId, String artifactKey,
                           int versionNo, Long sizeBytes, Instant createdAt) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ExternalCheck(UUID id, String nodeId, String status) {}

    public record RunError(String code) {}

    private record Scope(UUID keyId, UUID projectId, String status, String author, String search) {}
    private record Position(Scope scope, Instant createdAt, UUID id) {}

    public ExternalPage<Summary> list(ExternalActor actor, UUID projectId, String status, String createdBy,
                                      String search, int limit, String cursor) {
        access.requireProject(actor, projectId);
        if (createdBy != null && !"me".equals(createdBy)) {
            throw new ValidationException("created_by must be me");
        }
        if (limit < 1 || limit > 100) {
            throw new ValidationException("limit must be between 1 and 100");
        }
        var user = actor.requireUser();
        var scope = new Scope(actor.keyId(), projectId, status, createdBy == null ? null : user.getUsername(), search);
        var position = cursor == null ? null : decode(cursor, scope);
        var filter = new RunListFilter(null, projectId, scope.author(), statuses(status), search, null,
                position == null ? null : position.createdAt(), position == null ? null : position.id());
        var rows = authorization.listAccessibleRunViews(user, filter, 0, limit + 1);
        var items = rows.stream().limit(limit)
                .map(run -> new Summary(run.id(), run.status().name(), run.createdAt(), run.flowCanonicalName()))
                .toList();
        var last = rows.size() > limit ? rows.get(limit - 1) : null;
        return new ExternalPage<>(items, last == null ? null : encode(new Position(scope, last.createdAt(), last.id())));
    }

    private static Set<RunStatus> statuses(String value) {
        var result = EnumSet.noneOf(RunStatus.class);
        if (value != null) {
            try {
                for (String token : value.split(",", -1)) {
                    result.add(RunStatus.valueOf(token.trim().toUpperCase(Locale.ROOT)));
                }
            } catch (IllegalArgumentException invalid) {
                throw new ValidationException("Invalid status");
            }
        }
        return result;
    }

    private Position decode(String cursor, Scope scope) {
        if (cursor.length() > 4096) {
            throw new ValidationException("Invalid cursor");
        }
        try {
            var position = mapper.readValue(Base64.getUrlDecoder().decode(cursor), Position.class);
            if (position == null || !scope.equals(position.scope()) || position.id() == null
                    || position.createdAt() == null || !cursor.equals(encode(position))) {
                throw new ValidationException("Invalid cursor");
            }
            return position;
        } catch (IOException | IllegalArgumentException invalid) {
            throw new ValidationException("Invalid cursor");
        }
    }

    private String encode(Object position) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mapper.writeValueAsBytes(position));
        } catch (IOException invalid) {
            throw new ValidationException("Invalid cursor");
        }
    }

    public Object read(ExternalActor actor, UUID runId, String attemptsCursor, String artifactsCursor) {
        var run = access.requireRun(actor, runId);
        if (actor.system()) {
            return new SystemStatus(run.id(), run.status().name());
        }
        for (int attempt = 0; ; attempt++) {
            var gate = visibleGate(actor, runId);
            var attempts = attempts(actor, runId, attemptsCursor);
            var artifacts = artifacts(actor, runId, artifactsCursor);
            var external = checks.findByRunId(runId).stream()
                    .filter(check -> runId.equals(check.runId()))
                    .map(check -> new ExternalCheck(check.id(), check.nodeId(), check.status())).toList();
            var latest = runtime.findRunView(runId);
            if (latest == null || !run.projectId().equals(latest.projectId())) {
                throw new NotFoundException("Run not found");
            }
            boolean changed = latest.resourceVersion() != run.resourceVersion();
            if (!changed || attempt == 1) {
                return new Snapshot(run.id(), run.projectId(), run.status().name(), run.resourceVersion(),
                        run.currentNodeId(), gate, attempts.items(), artifacts.items(),
                        attempts.nextCursor(), artifacts.nextCursor(), external,
                        run.errorCode() == null ? null : new RunError(run.errorCode()), changed);
            }
            run = access.requireRun(actor, runId);
        }
    }

    private CurrentGate visibleGate(ExternalActor actor, UUID runId) {
        var gate = runtime.findCurrentGateView(runId).orElse(null);
        if (gate == null || !runId.equals(gate.runId())) return null;
        try {
            var visible = owner.requireGateView(gate.id(), actor.requireUser());
            if (!runId.equals(visible.getRunId()) || visible.getResourceVersion() != gate.resourceVersion()) return null;
            Approval approval = null;
            if (gate.gateKind() == GateKind.HUMAN_APPROVAL) {
                var files = gateFiles.visible(runId, gate.id(), gate.resourceVersion()).stream()
                        .map(file -> new GateFile(file.artifactVersionId(), file.filename(), file.sizeBytes())).toList();
                approval = new Approval(files);
            }
            return new CurrentGate(gate.id(), gate.resourceVersion(), gate.gateKind().name(),
                    gate.status().name(), gate.nodeExecutionId(), approval);
        } catch (ArtifactDownload.Failure stale) {
            if (stale.reason() != ArtifactDownload.Reason.GATE_VERSION_CONFLICT) {
                throw stale;
            }
            return null;
        } catch (ForbiddenException | NotFoundException hidden) {
            return null;
        }
    }

    private ExternalPage<Attempt> attempts(ExternalActor actor, UUID runId, String cursor) {
        var rows = runtime.findNodeViews(runId).stream()
                .filter(node -> runId.equals(node.runId()))
                .map(node -> new Attempt(node.nodeId(), node.id(), node.attemptNo(), node.status().name(),
                        Boolean.TRUE.equals(node.currentLine()), node.startedAt(), node.finishedAt()))
                .sorted(Comparator.comparing(Attempt::nodeExecutionId, Comparator.comparing(UUID::toString)))
                .toList();
        return ExternalPage.of(mapper, actor, "attempts", runId.toString(), DETAIL_LIMIT, cursor, rows,
                row -> row.nodeExecutionId().toString());
    }

    private ExternalPage<Artifact> artifacts(ExternalActor actor, UUID runId, String cursor) {
        var rows = runtime.findArtifactViews(runId).stream()
                .filter(file -> runId.equals(file.runId()))
                .map(file -> new Artifact(file.id(), file.nodeExecutionId(), file.nodeId(), file.artifactKey(),
                        file.versionNo(), file.sizeBytes(), file.createdAt()))
                .sorted(Comparator.comparing(Artifact::artifactVersionId, Comparator.comparing(UUID::toString)))
                .toList();
        return ExternalPage.of(mapper, actor, "artifacts", runId.toString(), DETAIL_LIMIT, cursor, rows,
                row -> row.artifactVersionId().toString());
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record RunEvent(UUID eventId, Instant occurredAt, String eventType, UUID nodeExecutionId, String status,
                           String errorCode, String actorType, String actorId, UUID apiKeyId, String apiKeyName) {}

    private record EventPosition(UUID keyId, UUID runId, long ceiling, Instant time, UUID id) {}

    public ExternalPage<RunEvent> events(ExternalActor actor, UUID runId, int limit, String cursor) {
        actor.requireUser();
        access.requireRun(actor, runId);
        if (limit < 1 || limit > 100) {
            throw new ValidationException("limit must be between 1 and 100");
        }
        EventPosition position = cursor == null ? null : eventPosition(cursor, actor, runId);
        var events = runtime.findAuditViews(runId);
        long ceiling = position == null ? events.stream().mapToLong(AuditView::sequenceNo).max().orElse(0)
                : position.ceiling();
        var rows = events.stream()
                .filter(row -> runId.equals(row.runId()) && row.sequenceNo() <= ceiling)
                .filter(row -> position == null || row.eventTime().isBefore(position.time())
                        || row.eventTime().equals(position.time()) && row.id().compareTo(position.id()) < 0)
                .sorted(Comparator.comparing(AuditView::eventTime).thenComparing(AuditView::id).reversed())
                .limit(limit + 1L).toList();
        if (rows.size() <= limit) {
            return new ExternalPage<>(rows.stream().map(this::event).toList(), null);
        }
        var last = rows.get(limit - 1);
        var next = new EventPosition(actor.keyId(), runId, ceiling, last.eventTime(), last.id());
        return new ExternalPage<>(rows.subList(0, limit).stream().map(this::event).toList(), encode(next));
    }

    private EventPosition eventPosition(String cursor, ExternalActor actor, UUID runId) {
        if (cursor.length() > 1024) throw new ValidationException("Invalid cursor");
        try {
            var position = mapper.readValue(Base64.getUrlDecoder().decode(cursor), EventPosition.class);
            if (position == null || !actor.keyId().equals(position.keyId()) || !runId.equals(position.runId())
                    || position.time() == null || position.id() == null || position.ceiling() < 0
                    || !encode(position).equals(cursor)) {
                throw new ValidationException("Invalid cursor");
            }
            return position;
        } catch (IOException | IllegalArgumentException invalid) {
            throw new ValidationException("Invalid cursor");
        }
    }

    private RunEvent event(AuditView event) {
        com.fasterxml.jackson.databind.JsonNode payload = null;
        if (event.payloadJson() != null) {
            try {
                payload = mapper.readTree(event.payloadJson());
            } catch (IOException ignored) {
                // Older malformed events still expose their typed envelope.
            }
        }
        String status = code(payload, "status");
        String errorCode = code(payload, "error_code");
        String keyName = null;
        UUID keyId = null;
        if (payload != null && payload.hasNonNull("api_key_id") && payload.path("api_key_name").isTextual()) {
            try {
                keyId = UUID.fromString(payload.get("api_key_id").asText());
                keyName = payload.get("api_key_name").textValue();
            } catch (IllegalArgumentException ignored) {
                // Historical events without valid attribution do not establish an API identity.
            }
        }
        return new RunEvent(event.id(), event.eventTime(), event.eventType(), event.nodeExecutionId(), status,
                errorCode, event.actorType().name(), event.actorId(), keyId, keyName);
    }

    private static String code(com.fasterxml.jackson.databind.JsonNode payload, String field) {
        String value = payload == null ? null : payload.path(field).textValue();
        return value != null && value.matches("[a-zA-Z][A-Za-z0-9_]{0,95}") ? value : null;
    }

}
