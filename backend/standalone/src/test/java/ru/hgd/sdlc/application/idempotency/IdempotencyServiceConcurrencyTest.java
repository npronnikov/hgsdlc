package ru.hgd.sdlc.application.idempotency;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.application.auth.command.CreateUserCommand;
import ru.hgd.sdlc.application.auth.command.DeleteUserCommand;
import ru.hgd.sdlc.application.auth.port.in.UserIdentityQueries;
import ru.hgd.sdlc.application.auth.port.in.UserManagementCommandUseCase;
import ru.hgd.sdlc.application.authz.IdentityAuthorization;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.idempotency.IdempotencyRecord;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class IdempotencyServiceConcurrencyTest {
    @Autowired OperationGateway operations;
    @Autowired IdempotencyRepository receipts;
    @Autowired UserIdentityQueries users;
    @Autowired UserManagementCommandUseCase userManagement;
    @Autowired JdbcTemplate jdbc;

    @Test
    void competingCommandsReturnOneCommittedResult() throws Exception {
        var request = new OperationGateway.Request<>(UUID.randomUUID().toString(), "test-command", "hash", String.class);
        String businessKey = newBusinessSetting();
        var entered = new CountDownLatch(1);
        var contenderReachedReservationPath = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var response = new OperationGateway.Response<>(201, "winner");
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> operations.command(request, () -> {}, lock(businessKey), ignored -> {
                mutate(businessKey);
                entered.countDown();
                await(release);
                return response;
            }));
            try {
                assertTrue(entered.await(10, TimeUnit.SECONDS));
                var second = pool.submit(() -> operations.command(request, () -> {}, () -> {
                    contenderReachedReservationPath.countDown();
                    return lock(businessKey).get();
                }, ignored -> fail("A committed command must not be executed again")));
                assertTrue(contenderReachedReservationPath.await(10, TimeUnit.SECONDS));
                release.countDown();
                assertEquals(response, first.get(10, TimeUnit.SECONDS));
                assertEquals(response, second.get(10, TimeUnit.SECONDS));
                assertEquals("changed", businessSetting(businessKey));
                assertEquals(201, receipts.findByIdempotencyKeyAndScope(request.key(), request.scope())
                        .orElseThrow().getResponseStatus());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void businessAndSerializationFailuresRollbackAndReleaseTheSameKey() {
        var request = new OperationGateway.Request<>(UUID.randomUUID().toString(), "test-command", "hash", Object.class);
        String businessKey = newBusinessSetting();
        assertThrows(IllegalStateException.class, () -> operations.command(request, () -> {}, lock(businessKey), ignored -> {
            mutate(businessKey);
            throw new IllegalStateException("business failure");
        }));
        assertRollback(request, businessKey);
        assertThrows(ValidationException.class, () -> operations.command(request, () -> {}, lock(businessKey), ignored -> {
            mutate(businessKey);
            return new OperationGateway.Response<>(200, new UnserializableResponse());
        }));
        assertRollback(request, businessKey);

        var expected = new OperationGateway.Response<Object>(200, "accepted");
        assertEquals(expected, operations.command(request, () -> {}, lock(businessKey), ignored -> {
            mutate(businessKey);
            return expected;
        }));
        assertEquals(expected, opsReplay(request, () -> {}));
        assertEquals("changed", businessSetting(businessKey));
    }

    @Test
    void recreatedUsernameCannotReplayOriginalAccountReceipt() {
        String username = "receipt." + UUID.randomUUID().toString().replace("-", "");
        User original = createOperator(username);
        var request = OperationGateway.Request.userHttp(UUID.randomUUID().toString(), "flows.save", "same-hash",
                String.class, original.getId(), original.getCreatedAt());
        var response = new OperationGateway.Response<>(200, "original");
        assertEquals(response, operations.command(request, access(original), () -> null, ignored -> response));
        assertEquals(response, opsReplay(request, access(original)));
        var stored = receipts.findByIdempotencyKeyAndScope(request.key(), request.scope()).orElseThrow();
        assertEquals(original.getId(), stored.getActorUserId());
        assertEquals(200, stored.getResponseStatus());

        userManagement.deleteUser(new DeleteUserCommand(original.getId(), "admin"));
        assertThrows(ForbiddenException.class, () -> opsReplay(request, access(original)));
        User replacement = createOperator(username);
        assertNotEquals(original.getId(), replacement.getId());
        var reuse = OperationGateway.Request.userHttp(request.key(), request.scope(), request.hash(), String.class,
                replacement.getId(), replacement.getCreatedAt());
        assertThrows(ConflictException.class, () -> opsReplay(reuse, access(replacement)));
        assertThrows(ConflictException.class, () -> opsReplay(new OperationGateway.Request<>(request.key(),
                request.scope(), request.hash(), String.class), () -> {}));
        assertEquals(original.getId(), receipts.findById(stored.getId()).orElseThrow().getActorUserId());

        var fresh = OperationGateway.Request.userHttp(UUID.randomUUID().toString(), request.scope(), request.hash(),
                String.class, replacement.getId(), replacement.getCreatedAt());
        assertEquals(response, operations.command(fresh, access(replacement), () -> null, ignored -> response));
    }

    @ParameterizedTest
    @CsvSource({"flows.save,200", "skills.save,200", "subagents.save,200", "benchmark-definition-create,201",
            "benchmark-basket-copy,201", "benchmark-run-launch,201"})
    void historicalCompletedReceiptRequiresHashAccountPrecedenceAndCurrentAccess(String scope, int expectedStatus) {
        Instant receiptTime = Instant.parse("2026-01-01T10:00:00Z");
        String key = historicalReceipt(scope, receiptTime, true, "\"old-result\"");
        UUID actorId = UUID.randomUUID();
        var request = OperationGateway.Request.userHttp(key, scope, "hash", String.class, actorId,
                receiptTime.minusSeconds(1));
        assertEquals(new OperationGateway.Response<>(expectedStatus, "old-result"), opsReplay(request, () -> {}));
        assertNull(receipts.findByIdempotencyKeyAndScope(key, scope).orElseThrow().getActorUserId());
        assertThrows(ForbiddenException.class, () -> opsReplay(request, () -> { throw new ForbiddenException("revoked"); }));
        for (Instant created : new Instant[]{receiptTime, receiptTime.plusSeconds(1), null}) {
            var uncertain = OperationGateway.Request.userHttp(key, scope, "hash", String.class, actorId, created);
            assertThrows(ConflictException.class, () -> opsReplay(uncertain, () -> {}));
        }
        var changed = OperationGateway.Request.userHttp(key, scope, "changed-hash", String.class, actorId,
                receiptTime.minusSeconds(1));
        assertThrows(ConflictException.class, () -> opsReplay(changed, () -> {}));
    }

    @Test
    void incompleteOrUnknownStatusHistoricalReceiptsRemainReserved() {
        Instant receiptTime = Instant.parse("2026-01-01T10:00:00Z");
        UUID actorId = UUID.randomUUID();
        String incomplete = historicalReceipt("flows.save", receiptTime, false, null);
        var request = OperationGateway.Request.userHttp(incomplete, "flows.save", "hash", String.class, actorId,
                receiptTime.minusSeconds(1));
        assertThrows(ConflictException.class, () -> opsReplay(request, () -> {}));
        assertNull(receipts.findByIdempotencyKeyAndScope(incomplete, request.scope()).orElseThrow().getCompletedAt());

        String missingBody = historicalReceipt("flows.save", receiptTime, true, null);
        assertThrows(ConflictException.class, () -> opsReplay(OperationGateway.Request.userHttp(missingBody,
                "flows.save", "hash", String.class, actorId, receiptTime.minusSeconds(1)), () -> {}));
        String missingStatus = historicalReceipt("runs.create", receiptTime, true, "\"old-result\"");
        assertThrows(ConflictException.class, () -> opsReplay(OperationGateway.Request.userHttp(missingStatus,
                "runs.create", "hash", String.class, actorId, receiptTime.minusSeconds(1)), () -> {}));

        String contradictory = historicalReceipt("flows.save", receiptTime, true, "\"old-result\"");
        jdbc.update("UPDATE idempotency_keys SET completed_at=created_at - INTERVAL '1' SECOND WHERE idempotency_key=?",
                contradictory);
        assertThrows(ConflictException.class, () -> opsReplay(OperationGateway.Request.userHttp(contradictory,
                "flows.save", "hash", String.class, actorId, receiptTime.minusSeconds(1)), () -> {}));
    }

    @Test
    void historicalRunReceiptWithRecordedStatusReplaysWithoutLegacyStatusFallback() {
        Instant receiptTime = Instant.parse("2026-01-01T10:00:00Z");
        String key = historicalReceipt("runs.create", receiptTime, true, "\"original-run\"");
        jdbc.update("UPDATE idempotency_keys SET response_status=201 WHERE idempotency_key=?", key);
        var oldAccount = OperationGateway.Request.userHttp(key, "runs.create", "hash", String.class,
                UUID.randomUUID(), receiptTime.minusSeconds(1));
        assertEquals(new OperationGateway.Response<>(201, "original-run"), opsReplay(oldAccount, () -> {}));
        var laterAccount = OperationGateway.Request.userHttp(key, "runs.create", "hash", String.class,
                UUID.randomUUID(), receiptTime.plusSeconds(1));
        assertThrows(ConflictException.class, () -> opsReplay(laterAccount, () -> {}));
    }

    private User createOperator(String username) {
        return userManagement.createUser(new CreateUserCommand(username, "Receipt operator", "test-password-123",
                null, GlobalRole.FLOW_CONFIGURATOR, null, null)).user();
    }

    private Runnable access(User actor) {
        return () -> IdentityAuthorization.requireCatalogEdit(users.findById(actor.getId()).orElse(null));
    }

    private String historicalReceipt(String scope, Instant createdAt, boolean completed, String responseJson) {
        String key = UUID.randomUUID().toString();
        receipts.saveAndFlush(IdempotencyRecord.builder().id(UUID.randomUUID()).idempotencyKey(key).scope(scope)
                .requestHash("hash").createdAt(createdAt).completedAt(completed ? createdAt.plusSeconds(1) : null)
                .responseJson(responseJson).build());
        return key;
    }

    private <T> OperationGateway.Response<T> opsReplay(OperationGateway.Request<T> request, Runnable requireAccess) {
        return operations.command(request, requireAccess, () -> fail("Replay must not lock business state"),
                ignored -> fail("Replay must not execute business command"));
    }

    private void assertRollback(OperationGateway.Request<?> request, String businessKey) {
        assertEquals("initial", businessSetting(businessKey));
        assertTrue(receipts.findByIdempotencyKeyAndScope(request.key(), request.scope()).isEmpty());
    }

    private String newBusinessSetting() {
        String key = "receipt-test-" + UUID.randomUUID();
        jdbc.update("INSERT INTO system_settings(setting_key,setting_value,updated_at,updated_by) VALUES (?, 'initial', CURRENT_TIMESTAMP, 'test')", key);
        return key;
    }

    private Supplier<String> lock(String key) {
        return () -> jdbc.queryForObject("SELECT setting_value FROM system_settings WHERE setting_key=? FOR UPDATE", String.class, key);
    }

    private void mutate(String key) {
        jdbc.update("UPDATE system_settings SET setting_value='changed' WHERE setting_key=?", key);
    }

    private String businessSetting(String key) {
        return jdbc.queryForObject("SELECT setting_value FROM system_settings WHERE setting_key=?", String.class, key);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(20, TimeUnit.SECONDS));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    public static class UnserializableResponse {
        public String getValue() {
            throw new IllegalStateException("serialization failure");
        }
    }
}
