package ru.hgd.sdlc.adapters.persistence.execution;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.acp.AcpModelInfo;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.model.ExecutionModelProfile;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogStore;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.settings.WorkerExecutionSettings;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public class WorkerModelCatalogStoreImpl implements WorkerModelCatalogStore {
    private static final int SCHEMA_VERSION = 1;
    private static final Duration FAILED_RETRY_DELAY = Duration.ofSeconds(10);

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final Duration validity;
    private final Duration refreshDeadline;
    private final Duration leaseDuration;

    public WorkerModelCatalogStoreImpl(JdbcTemplate jdbc, ObjectMapper mapper, Duration validity,
            Duration refreshDeadline, Duration leaseDuration) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.validity = validity;
        this.refreshDeadline = refreshDeadline;
        this.leaseDuration = leaseDuration;
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<CatalogModels> readOrRequest(Selection selection) {
        if (!lockCurrentSettings(selection.settingsRevision())) {
            return Optional.empty();
        }
        String key = selection.profile().key();
        var existing = row(selection, false);
        if (existing != null && isFresh(existing, selection)) {
            return Optional.of(models(existing, selection));
        }
        jdbc.update("""
                INSERT INTO agent_model_catalog(profile_key)
                VALUES (?) ON CONFLICT (profile_key) DO NOTHING
                """, key);
        var locked = row(selection, true);
        if (isFresh(locked, selection)) {
            return Optional.of(models(locked, selection));
        }
        var refresh = locked.refresh();
        if (refresh == null || refresh.settingsRevision() != selection.settingsRevision()
                || refresh.state() == RefreshState.FAILED && !refresh.retryAt().isAfter(locked.now())) {
            writeRefresh(key, Refresh.requested(selection, locked.now(), refreshDeadline));
        } else if (refresh.state() != RefreshState.FAILED && !refresh.deadlineAt().isAfter(locked.now())) {
            writeRefresh(key, refresh.failed(locked.now(), "DEADLINE_EXPIRED"));
        }
        return Optional.empty();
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
        var snapshot = jdbc.query("""
                SELECT snapshot_json FROM agent_model_catalog
                WHERE profile_key = ? AND catalog_revision = ? FOR SHARE
                """, (result, index) -> decode(result.getString("snapshot_json"), Snapshot.class),
                prepared.profileKey(), prepared.catalogRevision()).stream().filter(Objects::nonNull).findFirst().orElse(null);
        var now = jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class).toInstant();
        if (snapshot == null || snapshot.schemaVersion() != SCHEMA_VERSION || snapshot.profile() == null
                || !prepared.profileKey().equals(snapshot.profile().key())
                || snapshot.settingsRevision() != prepared.settingsRevision()
                || snapshot.validUntil() == null || !snapshot.validUntil().isAfter(now)) {
            throw RunModelException.confirmationStale();
        }
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Optional<Claim> claim(Selection selection, Identity worker, Duration heartbeatTimeout) {
        if (!lockCurrentSettings(selection.settingsRevision()) || !lockReadyWorker(selection, worker, heartbeatTimeout)) {
            return Optional.empty();
        }
        var locked = row(selection, true);
        if (locked == null || locked.refresh() == null) {
            return Optional.empty();
        }
        var refresh = locked.refresh();
        Instant now = locked.now();
        if (refresh.settingsRevision() != selection.settingsRevision() || refresh.state() == RefreshState.FAILED) {
            return Optional.empty();
        }
        String key = selection.profile().key();
        if (!refresh.deadlineAt().isAfter(now)) {
            writeRefresh(key, refresh.failed(now, "DEADLINE_EXPIRED"));
            return Optional.empty();
        }
        if (refresh.state() == RefreshState.RUNNING && refresh.leaseUntil().isAfter(now)) {
            return Optional.empty();
        }
        UUID attempt = UUID.randomUUID();
        Instant leaseUntil = now.plus(leaseDuration);
        if (refresh.deadlineAt().isBefore(leaseUntil)) {
            leaseUntil = refresh.deadlineAt();
        }
        writeRefresh(key, refresh.running(attempt, worker, leaseUntil));
        return Optional.of(new Claim(selection, attempt, worker));
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean finish(Claim claim, Outcome outcome, List<AcpModelInfo> models, Duration heartbeatTimeout) {
        var selection = claim.selection();
        if (!lockCurrentSettings(selection.settingsRevision()) || !lockReadyWorker(selection, claim.worker(), heartbeatTimeout)) {
            return false;
        }
        var locked = row(selection, true);
        if (locked == null || locked.refresh() == null || !locked.refresh().isCurrent(claim, locked.now())) {
            return false;
        }
        var refresh = locked.refresh();
        String key = selection.profile().key();
        switch (outcome) {
            case PUBLISH -> {
                if (models.isEmpty()) {
                    throw new IllegalArgumentException("Only a nonempty model catalog can be published");
                }
                var storedModels = models.stream()
                        .map(model -> new SnapshotModel(model.modelId(), model.name(), model.description())).toList();
                var snapshot = new Snapshot(SCHEMA_VERSION, selection.profile(), selection.settingsRevision(), storedModels,
                        locked.now(), locked.now().plus(validity), claim.worker().workerId(),
                        claim.worker().incarnationId());
                jdbc.update("""
                        UPDATE agent_model_catalog
                        SET catalog_revision = catalog_revision + 1, snapshot_json = ?, refresh_json = NULL
                        WHERE profile_key = ?
                        """, encode(snapshot), key);
            }
            case FAILED -> writeRefresh(key, refresh.failed(locked.now(), "DISCOVERY_FAILED"));
            case BUSY -> writeRefresh(key, refresh.pending());
        }
        return true;
    }

    private boolean lockCurrentSettings(long settingsRevision) {
        return jdbc.queryForList("""
                SELECT setting_value FROM system_settings WHERE setting_key = ? FOR SHARE
                """, String.class, WorkerExecutionSettings.REVISION_KEY)
                .stream().anyMatch(Long.toString(settingsRevision)::equals);
    }

    private boolean lockReadyWorker(Selection selection, Identity worker, Duration heartbeatTimeout) {
        return !jdbc.queryForList("""
                SELECT worker_id FROM run_workers
                WHERE worker_id = ? AND incarnation_id = ? AND state = 'READY' AND capacity > 0
                  AND execution_profile_key = ? AND settings_applied_revision = ?
                  AND last_heartbeat_at > clock_timestamp() - (? * interval '1 millisecond')
                FOR SHARE
                """, String.class, worker.workerId(), worker.incarnationId(),
                selection.profile().executionProfileKey(), selection.settingsRevision(), heartbeatTimeout.toMillis())
                .isEmpty();
    }

    private Row row(Selection selection, boolean lock) {
        var query = """
                SELECT catalog_revision, snapshot_json, refresh_json
                FROM agent_model_catalog WHERE profile_key = ?
                """ + (lock ? "FOR UPDATE" : "");
        var stored = jdbc.query(query, (result, index) -> {
            var snapshot = decode(result.getString("snapshot_json"), Snapshot.class);
            var refresh = decode(result.getString("refresh_json"), Refresh.class);
            if ((snapshot != null && (snapshot.schemaVersion() != SCHEMA_VERSION
                    || !selection.profile().equals(snapshot.profile())))
                    || (refresh != null && (refresh.schemaVersion() != SCHEMA_VERSION
                    || !selection.profile().equals(refresh.profile())))) {
                throw RunModelException.catalogUnavailable();
            }
            return new StoredCatalog(result.getLong("catalog_revision"), snapshot, refresh);
        }, selection.profile().key()).stream().findFirst();
        if (stored.isEmpty()) {
            return null;
        }
        // A contended row lock may wait past a lease or refresh deadline.
        var now = jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class).toInstant();
        var catalog = stored.orElseThrow();
        return new Row(catalog.revision(), catalog.snapshot(), catalog.refresh(), now);
    }

    private static boolean isFresh(Row row, Selection selection) {
        return row.snapshot() != null && row.revision() > 0 && row.snapshot().models() != null
                && !row.snapshot().models().isEmpty() && row.snapshot().validUntil() != null
                && row.snapshot().validUntil().isAfter(row.now())
                && row.snapshot().settingsRevision() == selection.settingsRevision();
    }

    private static CatalogModels models(Row row, Selection selection) {
        var profile = selection.profile();
        var models = row.snapshot().models().stream()
                .map(model -> new AcpModelInfo(model.modelId(), model.name(), model.description())).toList();
        return new CatalogModels(models, profile.key(), profile.executionProfileKey(),
                profile.profileRevision(), row.revision(), selection.settingsRevision());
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

    private record StoredCatalog(long revision, Snapshot snapshot, Refresh refresh) {}

    private record Row(long revision, Snapshot snapshot, Refresh refresh, Instant now) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    private record Snapshot(int schemaVersion, ExecutionModelProfile profile, long settingsRevision,
                            List<SnapshotModel> models, Instant observedAt, Instant validUntil,
                            String sourceWorkerId, UUID sourceIncarnationId) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    private record SnapshotModel(String modelId, String name, String description) {}

    private enum RefreshState { PENDING, RUNNING, FAILED }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    private record Refresh(int schemaVersion, ExecutionModelProfile profile, long settingsRevision,
                           RefreshState state, UUID attemptId, String workerId, UUID incarnationId,
                           Instant leaseUntil, Instant requestedAt, Instant deadlineAt, Instant retryAt, String error) {
        private Refresh {
            if (state == null || deadlineAt == null || requestedAt == null
                    || state == RefreshState.RUNNING && (attemptId == null || workerId == null
                    || incarnationId == null || leaseUntil == null)
                    || state == RefreshState.FAILED && retryAt == null) {
                throw new IllegalArgumentException("Invalid model catalog refresh");
            }
        }

        static Refresh requested(Selection selection, Instant now, Duration deadline) {
            return new Refresh(SCHEMA_VERSION, selection.profile(), selection.settingsRevision(), RefreshState.PENDING,
                    null, null, null, null, now, now.plus(deadline), null, null);
        }

        Refresh pending() {
            return new Refresh(schemaVersion, profile, settingsRevision, RefreshState.PENDING,
                    null, null, null, null, requestedAt, deadlineAt, null, null);
        }

        Refresh running(UUID attempt, Identity worker, Instant lease) {
            return new Refresh(schemaVersion, profile, settingsRevision, RefreshState.RUNNING,
                    attempt, worker.workerId(), worker.incarnationId(), lease, requestedAt, deadlineAt, null, null);
        }

        Refresh failed(Instant now, String errorCode) {
            return new Refresh(schemaVersion, profile, settingsRevision, RefreshState.FAILED,
                    attemptId, workerId, incarnationId, null, requestedAt, deadlineAt,
                    now.plus(FAILED_RETRY_DELAY), errorCode);
        }

        boolean isCurrent(Claim claim, Instant now) {
            return state == RefreshState.RUNNING && claim.attemptId().equals(attemptId)
                    && claim.worker().workerId().equals(workerId) && claim.worker().incarnationId().equals(incarnationId)
                    && claim.selection().settingsRevision() == settingsRevision
                    && leaseUntil.isAfter(now) && deadlineAt.isAfter(now);
        }
    }
}
