package ru.hgd.sdlc.adapters.persistence.webhook;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.application.webhook.port.out.NotificationOutboxPort;
import ru.hgd.sdlc.domain.webhook.OutboundHookRecordEntity;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Durable per-hook work. All lease and completion transitions run in independent short transactions. */
public final class NotificationOutbox implements NotificationOutboxPort {
    private static final Duration LEASE = Duration.ofSeconds(30);
    private final JdbcTemplate jdbc;
    private final WebhookRepository hooks;
    private final TransactionTemplate independent;
    private final String clockSql;

    public NotificationOutbox(JdbcTemplate jdbc, WebhookRepository hooks, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.hooks = hooks;
        clockSql = jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<String>) connection ->
                "PostgreSQL".equals(connection.getMetaData().getDatabaseProductName()) ? "clock_timestamp()" : "CURRENT_TIMESTAMP");
        independent = new TransactionTemplate(transactions);
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Joins the notification-producing transaction. */
    public UUID enqueue(UUID runId, UUID hookId, WebhookEvent event, String payload) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO notification_deliveries(id,run_id,hook_id,event,payload_json,created_at,next_attempt_at)
                VALUES (?,?,?,?,?,?,?)
                """, id, runId, hookId, event.name(), payload, now(), now().plusSeconds(10));
        return id;
    }

    public List<UUID> due(int limit) {
        return independent.execute(status -> jdbc.queryForList("""
                SELECT id FROM notification_deliveries
                WHERE pause_reason IS NULL AND next_attempt_at <= CURRENT_TIMESTAMP AND (lease_until IS NULL OR lease_until <= CURRENT_TIMESTAMP)
                ORDER BY next_attempt_at, created_at, id LIMIT ?
                """, UUID.class, limit));
    }

    public Optional<Claim> claim(UUID id, boolean immediate) {
        return independent.execute(status -> {
            var rows = jdbc.query("""
                    SELECT run_id,hook_id,event,payload_json,attempt_count,next_attempt_at,lease_until,pause_reason
                    FROM notification_deliveries WHERE id=? FOR UPDATE
                    """, (row, index) -> new Pending(row.getObject("run_id", UUID.class),
                    row.getObject("hook_id", UUID.class), WebhookEvent.valueOf(row.getString("event")),
                    row.getString("payload_json"), row.getInt("attempt_count"),
                    row.getObject("next_attempt_at", OffsetDateTime.class),
                    row.getObject("lease_until", OffsetDateTime.class), row.getString("pause_reason")), id);
            if (rows.isEmpty()) return Optional.empty();
            var pending = rows.getFirst();
            var now = now();
            if (pending.pauseReason() != null || pending.next().isAfter(now) && !(immediate && pending.attempt() == 0)
                    || pending.leaseUntil() != null && pending.leaseUntil().isAfter(now)) {
                return Optional.empty();
            }
            var destination = readDestination(pending.hookId());
            if (destination.isEmpty()) {
                jdbc.update("DELETE FROM notification_deliveries WHERE id=?", id);
                return Optional.empty();
            }
            UUID token = UUID.randomUUID();
            int attempt = Math.addExact(pending.attempt(), 1);
            jdbc.update("""
                    UPDATE notification_deliveries SET attempt_count=?, lease_token=?, lease_until=? WHERE id=?
                    """, attempt, token, now.plus(LEASE), id);
            return Optional.of(new Claim(id, pending.runId(), pending.hookId(), pending.event(), pending.payload(),
                    attempt, token, destination.orElseThrow()));
        });
    }

    public Optional<Destination> currentDestination(UUID hookId) {
        return independent.execute(status -> readDestination(hookId));
    }

    private Optional<Destination> readDestination(UUID hookId) {
        return jdbc.query("""
                SELECT url, method, header_name, secret_ref FROM outbound_hook WHERE id=?
                """, (row, index) -> new Destination(row.getString("url"), row.getString("method"),
                row.getString("header_name"), row.getString("secret_ref")), hookId).stream().findFirst();
    }

    public boolean pause(Claim claim, PauseReason reason) {
        return Boolean.TRUE.equals(independent.execute(status -> jdbc.update("""
                UPDATE notification_deliveries
                SET pause_reason=?, paused_at=%s, lease_token=NULL, lease_until=NULL
                WHERE id=? AND lease_token=? AND lease_until > %s
                """.formatted(clockSql, clockSql), reason.name(), claim.id(), claim.token()) == 1));
    }

    public Map<UUID, Long> pausedCounts(UUID projectId) {
        return jdbc.query("""
                SELECT d.hook_id, count(*) FROM notification_deliveries d
                JOIN outbound_hook h ON h.id=d.hook_id
                WHERE h.project_id=? AND d.pause_reason='SECRET_UNAVAILABLE' GROUP BY d.hook_id
                """, rows -> {
            Map<UUID, Long> counts = new HashMap<>();
            while (rows.next()) counts.put(rows.getObject(1, UUID.class), rows.getLong(2));
            return counts;
        }, projectId);
    }

    public long pausedCount(UUID hookId) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM notification_deliveries WHERE hook_id=? AND pause_reason='SECRET_UNAVAILABLE'
                """, Long.class, hookId);
    }

    /** Joins the hook-management transaction, under the hook owner's lock. */
    public int resume(UUID hookId) {
        return jdbc.update("""
                UPDATE notification_deliveries SET pause_reason=NULL, paused_at=NULL,
                    next_attempt_at=%s, attempt_count=0
                WHERE hook_id=? AND pause_reason='SECRET_UNAVAILABLE'
                """.formatted(clockSql), hookId);
    }

    public boolean retry(Claim claim, Duration delay) {
        return Boolean.TRUE.equals(independent.execute(status -> jdbc.update("""
                UPDATE notification_deliveries SET next_attempt_at=?, lease_token=NULL, lease_until=NULL
                WHERE id=? AND lease_token=? AND lease_until > %s
                """.formatted(clockSql), now().plus(delay), claim.id(), claim.token()) == 1));
    }

    public boolean complete(Claim claim, Integer httpStatus, String error) {
        return Boolean.TRUE.equals(independent.execute(status -> {
            var leases = jdbc.query("""
                    SELECT lease_token,lease_until FROM notification_deliveries WHERE id=? FOR UPDATE
                    """, (row, index) -> new CurrentLease(row.getObject("lease_token", UUID.class),
                    row.getObject("lease_until", OffsetDateTime.class)), claim.id());
            if (leases.isEmpty() || !Objects.equals(leases.getFirst().token(), claim.token())
                    || leases.getFirst().until() == null || !leases.getFirst().until().isAfter(now())) return false;
            hooks.saveOutboundHookRecord(OutboundHookRecordEntity.builder().id(claim.id())
                    .runId(claim.runId()).hookId(claim.hookId()).event(claim.event()).payloadJson(claim.payload())
                    .httpStatus(httpStatus).error(error).firedAt(now().toInstant()).build());
            return jdbc.update("DELETE FROM notification_deliveries WHERE id=? AND lease_token=?",
                    claim.id(), claim.token()) == 1;
        }));
    }

    private OffsetDateTime now() {
        return jdbc.queryForObject("SELECT " + clockSql, OffsetDateTime.class);
    }

    private record CurrentLease(UUID token, OffsetDateTime until) {}
    private record Pending(UUID runId, UUID hookId, WebhookEvent event, String payload, int attempt,
                           OffsetDateTime next, OffsetDateTime leaseUntil, String pauseReason) {}
}
