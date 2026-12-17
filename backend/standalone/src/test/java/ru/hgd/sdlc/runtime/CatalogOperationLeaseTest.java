package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.adapters.persistence.execution.CatalogOperationLeaseStoreImpl;
import ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore.Kind;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CatalogOperationLeaseTest {
    private static final DriverManagerDataSource DATABASE = new DriverManagerDataSource(
            "jdbc:h2:mem:catalog-lock-" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
    private static final JdbcTemplate JDBC = new JdbcTemplate(DATABASE);
    private static final Duration TTL = Duration.ofMinutes(2);

    @BeforeAll
    static void migrate() {
        WorkerSchemaTestDatabase.migrate(DATABASE);
    }

    @AfterAll
    static void close() {
        JDBC.execute("SHUTDOWN");
    }

    @Test
    void expiredTokenCannotRenewWriteOrReleaseItsSuccessor() throws Exception {
        var first = new CatalogOperationLeaseStoreImpl(JDBC);
        var second = new CatalogOperationLeaseStoreImpl(JDBC);
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(DATABASE));
        try (var executor = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var contenders = java.util.List.of(first, second).stream().map(store -> executor.submit(() -> {
                start.await();
                return store.tryAcquire(Kind.FULL_REPAIR, TTL);
            })).toList();
            start.countDown();
            var a = contenders.getFirst().get(5, TimeUnit.SECONDS);
            var b = contenders.getLast().get(5, TimeUnit.SECONDS);
            assertThat(a.isPresent()).isNotEqualTo(b.isPresent());
            UUID old = a.orElseGet(b::orElseThrow);
            try {
                assertThat(first.renew(old, TTL)).isTrue();
                assertThatThrownBy(() -> transactions.executeWithoutResult(status -> first.lockForMutation()))
                        .isInstanceOf(ConflictException.class);
                transactions.executeWithoutResult(status -> first.lockForSnapshot());
                JDBC.update("UPDATE catalog_operation_lease SET lease_until=DATEADD('SECOND', -1, clock_timestamp())");
                UUID replacement = second.tryAcquire(Kind.PUBLISH, TTL).orElseThrow();
                assertThat(first.renew(old, TTL)).isFalse();
                assertThatThrownBy(() -> transactions.executeWithoutResult(status -> first.lockCurrent(old)))
                        .isInstanceOf(ConflictException.class);
                first.release(old);
                assertThat(second.isCurrent(replacement)).isTrue();
                transactions.executeWithoutResult(status -> second.lockCurrent(replacement));
                second.release(replacement);
            } finally {
                first.release(old);
            }
        }
    }
}
