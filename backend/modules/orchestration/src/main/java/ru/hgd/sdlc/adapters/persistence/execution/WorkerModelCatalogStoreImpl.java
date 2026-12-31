package ru.hgd.sdlc.adapters.persistence.execution;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.adapters.persistence.RuntimePersistenceDialect;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.event.ModelCatalogRefreshQueued;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public class WorkerModelCatalogStoreImpl implements WorkerModelCatalogStore {
    private static final Duration FAILED_RETRY_DELAY = Duration.ofSeconds(10);

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final RuntimePersistenceDialect dialect;
    private final Duration validity;
    private final Duration refreshDeadline;
    private final Duration leaseDuration;
    private final ApplicationEventPublisher events;

    public WorkerModelCatalogStoreImpl(JdbcTemplate jdbc, ObjectMapper mapper, Duration validity,
            Duration refreshDeadline, Duration leaseDuration, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.dialect = RuntimePersistenceDialect.from(jdbc);
        if (validity.isZero() || validity.isNegative()) {
            throw new IllegalArgumentException("Model catalog TTL must be positive");
        }
        this.validity = validity;
        this.refreshDeadline = refreshDeadline;
        this.leaseDuration = leaseDuration;
        this.events = events;
    }

    @Override
    public long publishedRevision(String codingAgent) {
        return jdbc.queryForObject("""
                SELECT COALESCE(MAX(catalog_revision), 0) FROM agent_model_catalog
                WHERE profile_key = ? AND snapshot_json IS NOT NULL
                """, Long.class, WorkerModelCatalogStore.catalogKey(codingAgent));
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Lookup readOrRequest(Selection selection) {
        if (!lockCurrentSettings(selection.settingsRevision())) {
            return new Lookup(Optional.empty(), Optional.empty());
        }
        String key = selection.catalogKey();
        var existing = row(key, "");
        if (existing != null && isFresh(existing)) {
            return new Lookup(Optional.of(models(existing, selection)), Optional.empty());
        }
        var locked = lockOrCreate(key, existing);
        if (isFresh(locked)) {
            return new Lookup(Optional.of(models(locked, selection)), Optional.empty());
        }
        return new Lookup(Optional.empty(),
                requestLocked(key, locked, RefreshReason.MISSING_SNAPSHOT).map(Refresh::checkId));
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<CatalogModels> read(Selection selection) {
        if (!lockCurrentSettings(selection.settingsRevision())) {
            return Optional.empty();
        }
        var existing = row(selection.catalogKey(), "");
        return existing != null && isFresh(existing) ? Optional.of(models(existing, selection)) : Optional.empty();
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<CheckStatus> requestCheck(Selection selection, RefreshReason reason, Duration heartbeatTimeout) {
        if (!lockCurrentSettings(selection.settingsRevision())) {
            return Optional.empty();
        }
        var existing = row(selection.catalogKey(), "");
        var locked = lockOrCreate(selection.catalogKey(), existing);
        return requestLocked(selection.catalogKey(), locked, reason)
                .map(refresh -> status(selection, refresh, locked.now(), heartbeatTimeout));
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public CheckStatus checkStatus(Selection selection, UUID checkId, Duration heartbeatTimeout) {
        var row = row(selection.catalogKey(), "");
        var refresh = row == null ? null : row.refresh();
        if (refresh == null || !refresh.checkId().equals(checkId)) {
            return new CheckStatus(checkId, CheckState.SUPERSEDED, null, 0, null);
        }
        return status(selection, refresh, row.now(), heartbeatTimeout);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockSettingsForConfirmation(CatalogModels prepared) {
        if (!lockCurrentSettings(prepared.settingsRevision())) {
            throw RunModelException.confirmationStale();
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockSnapshotForConfirmation(CatalogModels prepared) {
        var locked = row(prepared.profileKey(), dialect.shareLock());
        if (locked == null || locked.revision() != prepared.catalogRevision() || !isFresh(locked)) {
            throw RunModelException.confirmationStale();
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void clearConfiguration(String codingAgent) {
        jdbc.update("""
                UPDATE agent_model_catalog
                SET configuration_revision = configuration_revision + 1,
                    catalog_revision = catalog_revision + 1, snapshot_json = NULL, refresh_json = NULL
                WHERE profile_key = ?
                """, "agent:" + codingAgent);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean invalidateMissingModel(String catalogKey, long catalogRevision, String modelId) {
        var locked = row(catalogKey, "FOR UPDATE");
        if (locked == null || locked.revision() != catalogRevision || locked.snapshot() == null
                || locked.snapshot().models().stream().noneMatch(model -> model.modelId().equals(modelId))) {
            return false;
        }
        var refresh = locked.refresh();
        if (refresh == null || !refresh.active(locked.now())) {
            refresh = Refresh.requested(locked.now(), refreshDeadline, false);
        } else {
            refresh = refresh.forBackground();
        }
        jdbc.update("""
                UPDATE agent_model_catalog
                SET catalog_revision = catalog_revision + 1, snapshot_json = NULL, refresh_json = ?
                WHERE profile_key = ?
                """, encode(refresh), catalogKey);
        events.publishEvent(new ModelCatalogRefreshQueued());
        return true;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<Claim> claim(Selection selection, Identity worker, Duration heartbeatTimeout) {
        return claim(selection, worker, heartbeatTimeout, null);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<Claim> claim(Selection selection, Identity worker, Duration heartbeatTimeout, UUID checkId) {
        var existing = row(selection.catalogKey(), "");
        if (existing == null || !canClaim(existing, checkId)) {
            return Optional.empty();
        }
        if (!lockCurrentSettings(selection.settingsRevision()) || !lockReadyWorker(selection, worker, heartbeatTimeout)) {
            return Optional.empty();
        }
        var locked = row(selection.catalogKey(), "FOR UPDATE");
        if (locked == null || !canClaim(locked, checkId)) {
            return Optional.empty();
        }
        var refresh = locked.refresh();
        var now = locked.now();
        if (!refresh.deadlineAt().isAfter(now)) {
            writeRefresh(selection.catalogKey(), refresh.failed(now, "DEADLINE_EXPIRED"));
            return Optional.empty();
        }
        UUID attempt = UUID.randomUUID();
        Instant leaseUntil = now.plus(leaseDuration);
        if (refresh.deadlineAt().isBefore(leaseUntil)) {
            leaseUntil = refresh.deadlineAt();
        }
        writeRefresh(selection.catalogKey(), refresh.running(attempt, worker, leaseUntil));
        return Optional.of(new Claim(selection, locked.configurationRevision(), attempt, worker));
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean finish(Claim claim, Outcome outcome, List<AcpModelInfo> models, Duration heartbeatTimeout) {
        return finish(claim, outcome, models, heartbeatTimeout, null);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean finish(Claim claim, Outcome outcome, List<AcpModelInfo> models, Duration heartbeatTimeout,
            String errorCode) {
        var selection = claim.selection();
        if (!lockCurrentSettings(selection.settingsRevision()) || !lockReadyWorker(selection, claim.worker(), heartbeatTimeout)) {
            return false;
        }
        var locked = row(selection.catalogKey(), "FOR UPDATE");
        if (locked == null || locked.configurationRevision() != claim.configurationRevision()
                || locked.refresh() == null || !locked.refresh().isCurrent(claim, locked.now())) {
            return false;
        }
        var refresh = locked.refresh();
        switch (outcome) {
            case PUBLISH -> {
                if (models.isEmpty()) {
                    throw new IllegalArgumentException("Only a nonempty model catalog can be published");
                }
                var storedModels = models.stream()
                        .map(model -> new SnapshotModel(model.modelId(), model.name(), model.description())).toList();
                var snapshot = new Snapshot(storedModels, locked.now(), locked.now().plus(validity),
                        claim.worker().workerId(), claim.worker().incarnationId());
                jdbc.update("""
                        UPDATE agent_model_catalog SET catalog_revision = catalog_revision + 1,
                            snapshot_json = ?, refresh_json = ? WHERE profile_key = ?
                        """, encode(snapshot), encode(refresh.succeeded(storedModels.size())), selection.catalogKey());
            }
            case FAILED -> writeRefresh(selection.catalogKey(),
                    refresh.failed(locked.now(), Objects.requireNonNullElse(errorCode, "DISCOVERY_FAILED")));
            case BUSY -> writeRefresh(selection.catalogKey(), refresh.pending());
        }
        return true;
    }

    private Optional<Refresh> requestLocked(String key, Row row, RefreshReason reason) {
        if (!needsRefresh(reason, row)) {
            return Optional.empty();
        }
        var refresh = row.refresh();
        if (refresh != null && refresh.active(row.now())) {
            if (reason == RefreshReason.MANUAL && refresh.onDemand()) {
                refresh = refresh.forBackground();
                writeRefresh(key, refresh);
                events.publishEvent(new ModelCatalogRefreshQueued());
            }
            return Optional.of(refresh);
        }
        if (reason == RefreshReason.MISSING_SNAPSHOT && refresh != null
                && refresh.retryAt() != null && refresh.retryAt().isAfter(row.now())) {
            return Optional.empty();
        }
        var requested = Refresh.requested(row.now(), refreshDeadline, reason == RefreshReason.MISSING_SNAPSHOT);
        writeRefresh(key, requested);
        if (reason == RefreshReason.MANUAL) {
            events.publishEvent(new ModelCatalogRefreshQueued());
        }
        return Optional.of(requested);
    }

    private boolean needsRefresh(RefreshReason reason, Row row) {
        return switch (reason) {
            case MANUAL -> true;
            case MISSING_SNAPSHOT -> !isFresh(row);
        };
    }

    private CheckStatus status(Selection selection, Refresh refresh, Instant now, Duration heartbeatTimeout) {
        if (refresh.inProgress() && !refresh.deadlineAt().isAfter(now)) {
            return new CheckStatus(refresh.checkId(), CheckState.FAILED, refresh.workerId(), 0, "DEADLINE_EXPIRED");
        }
        if (refresh.state() == RefreshState.SUCCEEDED || refresh.state() == RefreshState.FAILED
                || refresh.state() == RefreshState.RUNNING && refresh.leaseUntil().isAfter(now)) {
            return new CheckStatus(refresh.checkId(), CheckState.valueOf(refresh.state().name()),
                    refresh.workerId(), refresh.modelCount(), refresh.error());
        }
        var revisions = jdbc.queryForList("""
                SELECT settings_applied_revision FROM run_workers
                WHERE state = 'READY' AND capacity > 0 AND last_heartbeat_at > ?
                """, Long.class, OffsetDateTime.ofInstant(now.minus(heartbeatTimeout), ZoneOffset.UTC));
        CheckState state;
        if (revisions.contains(selection.settingsRevision())) {
            state = CheckState.QUEUED;
        } else if (revisions.isEmpty()) {
            state = CheckState.WAITING_FOR_WORKER;
        } else {
            state = CheckState.WAITING_FOR_SETTINGS;
        }
        return new CheckStatus(refresh.checkId(), state, null, 0, null);
    }

    private boolean lockCurrentSettings(long settingsRevision) {
        return jdbc.queryForList("""
                SELECT setting_value FROM system_settings WHERE setting_key = ?
                """ + dialect.shareLock(), String.class, WorkerExecutionSettings.REVISION_KEY)
                .stream().anyMatch(Long.toString(settingsRevision)::equals);
    }

    private boolean lockReadyWorker(Selection selection, Identity worker, Duration heartbeatTimeout) {
        var heartbeats = jdbc.queryForList("""
                SELECT last_heartbeat_at FROM run_workers
                WHERE worker_id = ? AND incarnation_id = ? AND state = 'READY' AND capacity > 0
                  AND execution_profile_key = ? AND settings_applied_revision = ?
                """ + dialect.shareLock(), OffsetDateTime.class, worker.workerId(), worker.incarnationId(),
                selection.executionProfileKey(), selection.settingsRevision());
        if (heartbeats.isEmpty()) {
            return false;
        }
        return heartbeats.getFirst().toInstant().isAfter(now().minus(heartbeatTimeout));
    }

    private Row lockOrCreate(String key, Row existing) {
        if (existing == null) {
            if (dialect == RuntimePersistenceDialect.H2) {
                // The H2 settings lock serializes inserts since H2 does not support a shared row lock.
                jdbc.update("""
                        INSERT INTO agent_model_catalog(profile_key)
                        SELECT CAST(? AS VARCHAR(255))
                        WHERE NOT EXISTS (SELECT 1 FROM agent_model_catalog WHERE profile_key = ?)
                        """, key, key);
            } else {
                jdbc.update("INSERT INTO agent_model_catalog(profile_key) VALUES (?) ON CONFLICT DO NOTHING", key);
            }
        }
        return Objects.requireNonNull(row(key, "FOR UPDATE"));
    }

    private Row row(String key, String lock) {
        var stored = jdbc.query("""
                SELECT catalog_revision, configuration_revision, snapshot_json, refresh_json
                FROM agent_model_catalog WHERE profile_key = ?
                """ + lock, (result, index) -> new StoredCatalog(
                result.getLong("catalog_revision"), result.getLong("configuration_revision"),
                decode(result.getString("snapshot_json"), Snapshot.class),
                decode(result.getString("refresh_json"), Refresh.class)), key);
        if (stored.isEmpty()) {
            return null;
        }
        var catalog = stored.getFirst();
        return new Row(catalog.revision(), catalog.configurationRevision(), catalog.snapshot(), catalog.refresh(), now());
    }

    private Instant now() {
        // Both dialects expose a live clock that advances while a transaction waits for a row lock.
        return jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class).toInstant();
    }

    private static boolean canClaim(Row row, UUID checkId) {
        var refresh = row.refresh();
        return refresh != null && (checkId == null ? !refresh.onDemand() : checkId.equals(refresh.checkId()))
                && refresh.inProgress() && (refresh.state() == RefreshState.PENDING
                || !refresh.leaseUntil().isAfter(row.now()) || !refresh.deadlineAt().isAfter(row.now()));
    }

    private static boolean isFresh(Row row) {
        return row.snapshot() != null && row.revision() > 0 && !row.snapshot().models().isEmpty()
                && row.snapshot().validUntil().isAfter(row.now());
    }

    private static CatalogModels models(Row row, Selection selection) {
        var models = row.snapshot().models().stream()
                .map(model -> new AcpModelInfo(model.modelId(), model.name(), model.description())).toList();
        return new CatalogModels(models, selection.catalogKey(), selection.executionProfileKey(),
                Long.toString(row.configurationRevision()), row.revision(), selection.settingsRevision());
    }

    private void writeRefresh(String key, Refresh refresh) {
        jdbc.update("UPDATE agent_model_catalog SET refresh_json = ? WHERE profile_key = ?", encode(refresh), key);
    }

    private String encode(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException failure) {
            throw RunModelException.catalogUnavailable();
        }
    }

    private <T> T decode(String value, Class<T> target) {
        if (value == null) {
            return null;
        }
        try {
            return mapper.readValue(value, target);
        } catch (JsonProcessingException failure) {
            throw RunModelException.catalogUnavailable();
        }
    }

    private record StoredCatalog(long revision, long configurationRevision, Snapshot snapshot, Refresh refresh) {}
    private record Row(long revision, long configurationRevision, Snapshot snapshot, Refresh refresh, Instant now) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    private record Snapshot(List<SnapshotModel> models, Instant observedAt, Instant validUntil,
                            String sourceWorkerId, UUID sourceIncarnationId) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    private record SnapshotModel(String modelId, String name, String description) {}

    private enum RefreshState { PENDING, RUNNING, SUCCEEDED, FAILED }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    private record Refresh(UUID checkId, RefreshState state, UUID attemptId, String workerId, UUID incarnationId,
                           Instant leaseUntil, Instant deadlineAt, Instant retryAt, String error, int modelCount,
                           boolean onDemand) {
        static Refresh requested(Instant now, Duration deadline, boolean onDemand) {
            return new Refresh(UUID.randomUUID(), RefreshState.PENDING, null, null, null,
                    null, now.plus(deadline), null, null, 0, onDemand);
        }

        Refresh forBackground() {
            return new Refresh(checkId, state, attemptId, workerId, incarnationId,
                    leaseUntil, deadlineAt, retryAt, error, modelCount, false);
        }

        Refresh pending() {
            return new Refresh(checkId, RefreshState.PENDING, null, null, null,
                    null, deadlineAt, null, null, 0, onDemand);
        }

        Refresh running(UUID attempt, Identity worker, Instant lease) {
            return new Refresh(checkId, RefreshState.RUNNING, attempt, worker.workerId(), worker.incarnationId(),
                    lease, deadlineAt, null, null, 0, onDemand);
        }

        Refresh failed(Instant now, String errorCode) {
            return new Refresh(checkId, RefreshState.FAILED, null, workerId, null,
                    null, deadlineAt, now.plus(FAILED_RETRY_DELAY), errorCode, 0, onDemand);
        }

        Refresh succeeded(int count) {
            return new Refresh(checkId, RefreshState.SUCCEEDED, null, workerId, null,
                    null, deadlineAt, null, null, count, onDemand);
        }

        boolean inProgress() {
            return state == RefreshState.PENDING || state == RefreshState.RUNNING;
        }

        boolean active(Instant now) {
            return inProgress() && deadlineAt.isAfter(now);
        }

        boolean isCurrent(Claim claim, Instant now) {
            return state == RefreshState.RUNNING && claim.attemptId().equals(attemptId)
                    && claim.worker().workerId().equals(workerId) && claim.worker().incarnationId().equals(incarnationId)
                    && leaseUntil.isAfter(now) && deadlineAt.isAfter(now);
        }
    }
}
