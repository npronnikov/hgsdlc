package ru.hgd.sdlc.lab.runtime;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.domain.idempotency.IdempotencyRecord;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.time.Instant;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/** Application admission: immutable acceptance receipts are independent from owner delivery. */
@Service
public class OperationGateway {
    public enum Policy { DB_READ, DB_COMMAND, ACCEPT_AND_WAKE, OWNER_IO }
    public record Context(String operation, Policy policy, UUID actorId, UUID targetId, String commandKey) {}
    public record Reply(int status, String body) {}
    private final IdempotencyRepository receipts;
    private final ObjectMapper json;
    private final JdbcTemplate db;
    private final TransactionTemplate transaction;
    private final RunLockTrace locks;
    private final WorkerTestControls controls;

    public OperationGateway(IdempotencyRepository receipts, ObjectMapper json, JdbcTemplate db,
                            PlatformTransactionManager manager, RunLockTrace locks, WorkerTestControls controls) {
        this.receipts = receipts; this.json = json; this.db = db; this.locks = locks; this.controls = controls;
        transaction = new TransactionTemplate(manager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Access is checked before a ready receipt, without reserving a key or acquiring owner locks. */
    public Reply enter(Context context, Runnable authorize, Supplier<Reply> completed) {
        authorize.run();
        return completed.get();
    }

    public String hash(Object command) {
        try { return ChecksumUtil.sha256(json.writeValueAsString(command)); }
        catch (JsonProcessingException malformed) { throw new ValidationException("Cannot serialize operation command"); }
    }

    public Reply completed(String scope, String key, String hash, int legacyStatus) {
        return receipts.findByIdempotencyKeyAndScope(key, scope).map(saved -> {
            requireHash(saved, hash);
            if (saved.getCompletedAt() == null) return null;
            Integer status = db.queryForObject("SELECT response_status FROM idempotency_keys WHERE id=?", Integer.class, saved.getId());
            return new Reply(status == null ? legacyStatus : status, saved.getResponseJson());
        }).orElse(null);
    }

    /** A key lock, mutation, completed response and HTTP status share one short transaction. No transport here. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public <T> T accept(String scope, String key, String hash, Class<T> resultType, int httpStatus,
                        Function<Runnable, T> action) {
        if (scope == null || scope.isBlank() || scope.length() > 128 || key == null || key.isBlank() || hash == null) {
            throw new ValidationException("Operation scope, key and command hash are required");
        }
        UUID[] accepted = {null};
        T result;
        try {
            result = transaction.execute(tx -> {
                db.queryForObject("SELECT set_config('lock_timeout','3000ms',true)", String.class);
                long lock = db.query("SELECT k,pg_advisory_xact_lock(k) FROM (SELECT hashtextextended(?,0) k) target",
                        (row, index) -> row.getLong(1), scope + ":" + key).getFirst();
                locks.acquired("ADVISORY XACT LOCK", scope, lock);
                var existing = receipts.findByIdempotencyKeyAndScope(key, scope);
                if (existing.isPresent()) {
                    var saved = existing.get();
                    requireHash(saved, hash);
                    if (saved.getCompletedAt() == null) throw new ConflictException("Operation is in progress; retry the same key");
                    return decode(saved.getResponseJson(), resultType);
                }
                var receipt = receipts.saveAndFlush(IdempotencyRecord.builder().id(UUID.randomUUID())
                        .idempotencyKey(key).scope(scope).requestHash(hash).createdAt(Instant.now()).build());
                accepted[0] = receipt.getId();
                controls.hit(WorkerTestControls.Point.OPERATION_RESERVED, receipt.getId());
                T value = action.apply(() -> receipts.saveAndFlush(receipt));
                receipts.saveAndFlush(receipt);
                try { receipt.setResponseJson(json.writeValueAsString(value)); }
                catch (JsonProcessingException malformed) { throw new ValidationException("Cannot serialize operation receipt"); }
                receipt.setCompletedAt(Instant.now());
                receipts.saveAndFlush(receipt);
                db.update("UPDATE idempotency_keys SET response_status=? WHERE id=?", httpStatus, receipt.getId());
                return value;
            });
        } catch (org.springframework.dao.CannotAcquireLockException timeout) {
            throw new ConflictException("Operation is in progress; retry the same key");
        }
        if (accepted[0] != null) controls.hit(WorkerTestControls.Point.AFTER_OPERATION_COMMIT, accepted[0]);
        return result;
    }

    private void requireHash(IdempotencyRecord saved, String hash) {
        if (!hash.equals(saved.getRequestHash())) throw new ConflictException("Idempotency key reused with different request");
    }
    private <T> T decode(String body, Class<T> type) {
        try { return json.readValue(body, type); }
        catch (JsonProcessingException malformed) { throw new ValidationException("Cannot deserialize operation receipt"); }
    }
}
