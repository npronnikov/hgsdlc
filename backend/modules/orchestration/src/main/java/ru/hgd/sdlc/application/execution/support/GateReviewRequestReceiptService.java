package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.domain.idempotency.IdempotencyRecord;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.function.Function;

/** Short review commands commit their mutation and completed immutable result together. */
@Service
public class GateReviewRequestReceiptService {
    private final IdempotencyRepository repository;
    private final ObjectMapper mapper;
    private final TransactionTemplate transaction;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ActivityRequestContextPort requestContext;

    public GateReviewRequestReceiptService(IdempotencyRepository repository, ObjectMapper mapper,
            PlatformTransactionManager manager) {
        this.repository = repository;
        this.mapper = mapper;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * The caller checks current access before entering, including on replay, and enters without outer DB locks.
     * Action runs in the owned transaction. Managed entity results flush before serialization; immutable DTOs
     * that copy resource versions must use executeInTransactionWithFlush and flush before constructing them.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public <T> T executeInTransaction(UUID gateId, String operation, UUID actorId, UUID requestId,
            Object command, Class<T> resultType, Supplier<T> action) {
        return execute(gateId, operation, actorId, requestId, command, resultType, flush -> action.get());
    }

    /**
     * The callback flushes this same transaction, without committing it. Invoke it after mutations and before
     * copying scalar resource versions into the result DTO. Do not retain it or invoke it outside the action.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public <T> T executeInTransactionWithFlush(UUID gateId, String operation, UUID actorId, UUID requestId,
            Object command, Class<T> resultType, Function<Runnable, T> action) {
        return execute(gateId, operation, actorId, requestId, command, resultType, action);
    }

    private <T> T execute(UUID gateId, String operation, UUID actorId, UUID requestId,
            Object command, Class<T> resultType, Function<Runnable, T> action) {
        if (gateId == null || actorId == null || requestId == null || operation == null
                || !operation.matches("[a-z_]{1,40}")) {
            throw new ValidationException("Gate, actor, operation and UUID client_request_id are required");
        }
        String scope = "gate_review:" + operation + ":" + gateId + ":" + actorId;
        if (scope.length() > 128) throw new ValidationException("Gate review receipt scope is too long");
        String hash;
        try {
            hash = ChecksumUtil.sha256(mapper.writeValueAsString(command));
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Failed to serialize gate review request");
        }
        String key = requestId.toString();
        try {
            return transaction.execute(status -> {
                var existing = repository.findByIdempotencyKeyAndScope(key, scope);
                if (existing.isPresent()) return replay(existing.get(), hash, resultType);
                var receipt = repository.saveAndFlush(IdempotencyRecord.builder().id(UUID.randomUUID())
                        .idempotencyKey(key).scope(scope).requestHash(hash).createdAt(Instant.now()).build());
                // Flush reserves the unique key, but never commits an independent marker transaction.
                T result = action.apply(() -> repository.saveAndFlush(receipt));
                // Flush the shared persistence context BEFORE serializing managed entity resource versions.
                repository.saveAndFlush(receipt);
                try {
                    receipt.setResponseJson(mapper.writeValueAsString(result));
                } catch (JsonProcessingException ex) {
                    throw new ValidationException("Failed to serialize gate review result");
                }
                receipt.setCompletedAt(Instant.now());
                repository.saveAndFlush(receipt);
                return result;
            });
        } catch (DataIntegrityViolationException ex) {
            // The transaction above has already rolled back. Never query through its rollback-only context.
            return transaction.execute(status -> repository.findByIdempotencyKeyAndScope(key, scope)
                    .map(receipt -> replay(receipt, hash, resultType))
                    .orElseThrow(() -> new ConflictException("Gate review request is already in progress")));
        }
    }

    /** Caller owns the workflow lock, and enters without DB guards. A pending reservation survives I/O errors. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Reservation reserveFinalization(UUID gateId, String operation, UUID actorId, UUID requestId,
            Object command, java.util.function.BiFunction<Receipt, Runnable, GateFinalizationIntent> action) {
        if (gateId == null || actorId == null || requestId == null || operation == null
                || !operation.matches("[a-z_]{1,40}")) throw new ValidationException("Explicit UUID operation key and actor are required");
        String scope = "gate_review:" + operation + ":" + gateId + ":" + actorId;
        if (scope.length() > 128) throw new ValidationException("Gate review receipt scope is too long");
        String hash;
        try { hash = ChecksumUtil.sha256(mapper.writeValueAsString(command)); }
        catch (JsonProcessingException ex) { throw new ValidationException("Failed to serialize finalization command"); }
        var context = new Receipt(requestId.toString(), scope, hash);
        try {
            return transaction.execute(status -> {
                var existing = repository.findByIdempotencyKeyAndScope(context.key(), scope);
                if (existing.isPresent() && !hash.equals(existing.get().getRequestHash())) {
                    throw new ConflictException("Idempotency key reused with different request");
                }
                if (existing.isPresent() && existing.get().getCompletedAt() != null) {
                    return new Reservation(null, replay(existing.get(), hash,
                            ru.hgd.sdlc.application.execution.result.GateActionResult.class));
                }
                var receipt = existing.orElseGet(() -> repository.saveAndFlush(IdempotencyRecord.builder()
                        .id(UUID.randomUUID()).idempotencyKey(context.key()).scope(scope).requestHash(hash)
                        .createdAt(Instant.now()).build()));
                var intent = action.apply(context, () -> repository.saveAndFlush(receipt));
                repository.saveAndFlush(receipt);
                return new Reservation(intent, null);
            });
        } catch (DataIntegrityViolationException ex) {
            return transaction.execute(status -> repository.findByIdempotencyKeyAndScope(context.key(), scope)
                    .map(saved -> new Reservation(null, replay(saved, hash,
                            ru.hgd.sdlc.application.execution.result.GateActionResult.class)))
                    .orElseThrow(() -> new ConflictException("Gate finalization is already in progress")));
        }
    }

    /** Completes the pending receipt in the SAME transaction as gate/node/run/audit changes. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void completeFinalization(Receipt context, ru.hgd.sdlc.application.execution.result.GateActionResult result) {
        if (context == null) return; // Existing non-review/input/takeover callers do not reserve this receipt.
        var receipt = repository.findByIdempotencyKeyAndScope(context.key(), context.scope())
                .orElseThrow(() -> new ConflictException("Finalization reservation is missing"));
        if (!context.hash().equals(receipt.getRequestHash()) || receipt.getCompletedAt() != null) {
            throw new ConflictException("Finalization receipt changed before transition");
        }
        repository.saveAndFlush(receipt);
        try { receipt.setResponseJson(mapper.writeValueAsString(result)); }
        catch (JsonProcessingException ex) { throw new ValidationException("Failed to serialize final gate result"); }
        receipt.setCompletedAt(Instant.now());
        repository.saveAndFlush(receipt);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ru.hgd.sdlc.application.execution.result.GateActionResult completedFinalization(Receipt context) {
        return transaction.execute(status -> repository.findByIdempotencyKeyAndScope(context.key(), context.scope())
                .filter(receipt -> receipt.getCompletedAt() != null)
                .map(receipt -> replay(receipt, context.hash(), ru.hgd.sdlc.application.execution.result.GateActionResult.class))
                .orElse(null));
    }

    public record Receipt(String key, String scope, String hash) {}
    public record Reservation(GateFinalizationIntent intent, ru.hgd.sdlc.application.execution.result.GateActionResult completed) {}

    private <T> T replay(IdempotencyRecord receipt, String hash, Class<T> type) {
        if (!hash.equals(receipt.getRequestHash())) throw new ConflictException("Idempotency key reused with different request");
        if (receipt.getCompletedAt() == null) throw new ConflictException("Gate review request is already in progress");
        // the stored answer is returned again: no new action happens in this request, so the journal skips it
        if (requestContext != null) requestContext.markReplayed();
        try {
            return mapper.readValue(receipt.getResponseJson(), type);
        } catch (JsonProcessingException ex) {
            throw new ValidationException("Failed to deserialize gate review result");
        }
    }
}
