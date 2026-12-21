package ru.hgd.sdlc.application.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort;
import ru.hgd.sdlc.domain.idempotency.IdempotencyRecord;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

public class OperationGateway {
    private final IdempotencyRepository receipts;
    private final ObjectMapper mapper;
    private final RunWakeUseCase wakeup;
    private final TransactionTemplate transaction;
    /** Контекст запроса журнала действий; null — вне HTTP-запроса (фоновый поток). */
    private final ActivityRequestContextPort requestContext;

    public OperationGateway(IdempotencyRepository receipts, ObjectMapper mapper, RunWakeUseCase wakeup,
            PlatformTransactionManager transactions) {
        this(receipts, mapper, wakeup, transactions, null);
    }

    public OperationGateway(IdempotencyRepository receipts, ObjectMapper mapper, RunWakeUseCase wakeup,
            PlatformTransactionManager transactions, ActivityRequestContextPort requestContext) {
        this.receipts = receipts;
        this.mapper = mapper;
        this.wakeup = wakeup;
        this.transaction = new TransactionTemplate(transactions);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.requestContext = requestContext;
    }

    /** DB_READ can run on any API instance using the current access context. */
    @Transactional(readOnly = true)
    public <C, T> T read(Supplier<C> requireAccess, Function<C, T> query) {
        return query.apply(requireAccess.get());
    }

    /** DB_COMMAND and an owner's short acceptance transaction share the same receipt protocol. */
    @Transactional(propagation = Propagation.NEVER)
    public <C, T> Response<T> command(Request<T> request, Runnable requireAccess, Supplier<C> lockResource,
            Function<C, Response<T>> apply) {
        return commandPrepared(request, requireAccess, () -> null, ignored -> lockResource.get(),
                (resource, ignored) -> apply.apply(resource));
    }

    /** Resolve replays before preparing or changing a business resource. */
    @Transactional(propagation = Propagation.NEVER)
    public <P, C, T> Response<T> commandPrepared(Request<T> request, Runnable requireAccess, Supplier<P> prepare,
            Function<P, C> lockResource, BiFunction<C, P, Response<T>> apply) {
        return execute(request, requireAccess, prepare, lockResource, apply, ignored -> {});
    }

    @Transactional(propagation = Propagation.NEVER)
    public <C, T> Response<T> acceptAndWake(Request<T> request, Runnable requireAccess, Supplier<C> lockResource,
            Function<C, Acceptance<T>> accept) {
        return acceptPreparedAndWake(request, requireAccess, () -> null, lockResource,
                (resource, ignored) -> accept.apply(resource));
    }

    /** Validation and conversion can run without holding business or receipt locks. */
    @Transactional(propagation = Propagation.NEVER)
    public <P, C, T> Response<T> acceptPreparedAndWake(Request<T> request, Runnable requireAccess,
            Supplier<P> prepare, Supplier<C> lockResource, BiFunction<C, P, Acceptance<T>> accept) {
        return acceptPreparedAndWake(request, requireAccess, prepare, lockResource, accept, ignored -> {});
    }

    /**
     * Release successful preparation after the transaction and any replay resolution.
     * Release must be best effort and must not throw, including when the outcome is uncertain.
     */
    @Transactional(propagation = Propagation.NEVER)
    public <P, C, T> Response<T> acceptPreparedAndWake(Request<T> request, Runnable requireAccess,
            Supplier<P> prepare, Supplier<C> lockResource, BiFunction<C, P, Acceptance<T>> accept, Consumer<P> release) {
        return execute(request, requireAccess, prepare, ignored -> lockResource.get(), (resource, prepared) -> {
            Acceptance<T> accepted = accept.apply(resource, prepared);
            wakeup.wakeAfterCommit(accepted.runId());
            return accepted.response();
        }, release);
    }

    /** New OWNER_IO may reach the owner without holding database locks or an open receipt transaction. */
    @Transactional(propagation = Propagation.NEVER)
    public <T> Response<T> ownerIo(Request<T> request, Runnable requireAccess, Supplier<Response<T>> invokeOwner) {
        requireAccess.run();
        return findResponse(request).orElseGet(invokeOwner);
    }

    private <P, C, T> Response<T> execute(Request<T> request, Runnable requireAccess, Supplier<P> prepare,
            Function<P, C> lockResource, BiFunction<C, P, Response<T>> apply, Consumer<P> release) {
        requireAccess.run();
        var existing = findResponse(request);
        if (existing.isPresent()) {
            return existing.get();
        }
        P prepared;
        try {
            prepared = prepare.get();
        } catch (RuntimeException failure) {
            requireAccess.run();
            return findResponse(request).orElseThrow(() -> failure);
        }
        try {
            return transaction.execute(status -> {
                // Business rows precede the scoped key. The lock callback only loads the current resource;
                // status/version checks for a new command belong in apply, after the replay check.
                C resource = lockResource.apply(prepared);
                Instant now = Instant.now();
                var reservation = IdempotencyRecord.builder()
                        .id(UUID.randomUUID())
                        .idempotencyKey(request.key())
                        .scope(request.scope())
                        .requestHash(request.hash())
                        .actorUserId(request.actorUserId())
                        .createdAt(now)
                        .build();
                if (!receipts.reserveInCurrentTransaction(reservation)) {
                    // A concurrent acceptance won. Resolve it after leaving this transaction so access
                    // is refreshed even if the scoped key was blocked waiting for the other transaction.
                    throw new ConflictException("Operation receipt disappeared");
                }
                // Reservation can wait for another transaction to roll back. Refresh access after that
                // wait, while denial can still roll back the uncommitted reservation before any business write.
                requireAccess.run();
                Response<T> response = apply.apply(resource, prepared);
                try {
                    reservation.setResponseJson(mapper.writeValueAsString(response.body()));
                } catch (JsonProcessingException e) {
                    throw new ValidationException("Failed to serialize operation response");
                }
                reservation.setCompletedAt(Instant.now());
                receipts.completeOperation(reservation, response.status());
                return response;
            });
        } catch (RuntimeException failure) {
            requireAccess.run();
            return findResponse(request).orElseThrow(() -> failure);
        } finally {
            release.accept(prepared);
        }
    }

    private <T> Optional<Response<T>> findResponse(Request<T> request) {
        IdempotencyService.validateInput(request.key(), request.scope(), request.hash());
        return receipts.findByIdempotencyKeyAndScope(request.key(), request.scope()).map(record -> {
            if (!request.hash().equals(record.getRequestHash()) && !record.getRequestHash().equals(request.legacyHash())) {
                throw new ConflictException("Idempotency key reused with different request");
            }
            requireCompatibleActor(request, record);
            if (record.getCompletedAt() == null) {
                throw new ConflictException("Idempotency key is already in progress");
            }
            String body = record.getResponseJson();
            if (body == null || "null".equals(body.strip())) {
                throw new ConflictException("Operation receipt has no response body");
            }
            Integer status = record.getResponseStatus();
            if (status == null && record.getActorUserId() == null) {
                status = request.legacySuccessStatus();
            }
            if (status == null) {
                throw new ConflictException("Operation receipt has no HTTP status");
            }
            Response<T> response;
            try {
                response = new Response<>(status, mapper.readValue(body, request.responseType()));
            } catch (JsonProcessingException e) {
                throw new ValidationException("Failed to deserialize operation response");
            }
            // the stored answer is returned again: the command did not run in this request, and the journal must not
            // record it as a new action
            if (requestContext != null) {
                requestContext.markReplayed();
            }
            return response;
        });
    }

    private static void requireCompatibleActor(Request<?> request, IdempotencyRecord record) {
        UUID recordedActor = record.getActorUserId();
        if (recordedActor != null) {
            if (!recordedActor.equals(request.actorUserId())) {
                throw new ConflictException("Idempotency receipt belongs to a different account");
            }
            return;
        }
        // Historical user HTTP receipts only recorded the username in their request hash.
        // Equal or unknown timestamps cannot establish the required account precedence.
        Instant createdAt = record.getCreatedAt();
        if (request.actorUserId() != null && (request.actorCreatedAt() == null || createdAt == null
                || !request.actorCreatedAt().isBefore(createdAt)
                || (record.getCompletedAt() != null && record.getCompletedAt().isBefore(createdAt)))) {
            throw new ConflictException("Cannot verify the author of the historical idempotency receipt");
        }
    }

    public record Request<T>(String key, String scope, String hash, Class<T> responseType, String legacyHash,
                             UUID actorUserId, Instant actorCreatedAt, Integer legacySuccessStatus) {
        public Request(String key, String scope, String hash, Class<T> responseType) {
            this(key, scope, hash, responseType, null);
        }

        public Request(String key, String scope, String hash, Class<T> responseType, String legacyHash) {
            this(key, scope, hash, responseType, legacyHash, null, null, null);
        }

        public Request {
            if (legacySuccessStatus != null && (actorUserId == null
                    || !legacySuccessStatus.equals(knownLegacyStatus(scope)))) {
                throw new IllegalArgumentException("Invalid legacy success status for idempotency scope");
            }
        }

        public static <T> Request<T> userHttp(String key, String scope, String hash, Class<T> responseType,
                UUID actorUserId, Instant actorCreatedAt) {
            if (actorUserId == null) {
                throw new IllegalArgumentException("User HTTP receipt requires an account UUID");
            }
            return new Request<>(key, scope, hash, responseType, null, actorUserId, actorCreatedAt,
                    knownLegacyStatus(scope));
        }

        private static Integer knownLegacyStatus(String scope) {
            return switch (scope) {
                case "flows.save", "skills.save", "subagents.save" -> 200;
                case "benchmark-definition-create", "benchmark-basket-copy", "benchmark-run-launch" -> 201;
                case null, default -> null;
            };
        }
    }

    public record Response<T>(int status, T body) {}

    public record Acceptance<T>(UUID runId, Response<T> response) {}
}
