package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.persistence.execution.CatalogOperationLeaseStoreImpl;
import ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore;
import ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore.Kind;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
class CatalogOperationLeasePostgresTest {
    @Container
    static final PostgreSQLContainer<?> DATABASE = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void independentContextsFenceExpiredLeaseAndProtectSnapshots() {
        var dataSource = new DriverManagerDataSource(DATABASE.getJdbcUrl(), DATABASE.getUsername(), DATABASE.getPassword());
        WorkerSchemaTestDatabase.migrate(dataSource);
        Duration ttl = Duration.ofMinutes(2);
        var jdbc = new JdbcTemplate(dataSource);
        try (var contextA = context(dataSource); var contextB = context(dataSource)) {
            var first = contextA.getBean(CatalogOperationLeaseStore.class);
            var second = contextB.getBean(CatalogOperationLeaseStore.class);
            var transaction = new TransactionTemplate(contextB.getBean(PlatformTransactionManager.class));
            UUID old = first.tryAcquire(Kind.FULL_REPAIR, ttl).orElseThrow();
            assertThat(second.tryAcquire(Kind.PUBLISH, ttl)).isEmpty();
            assertThat(first.renew(old, ttl)).isTrue();
            assertThatThrownBy(() -> transaction.executeWithoutResult(status -> second.lockForMutation()))
                    .isInstanceOf(ConflictException.class);
            transaction.executeWithoutResult(status -> second.lockForSnapshot());
            jdbc.update("UPDATE catalog_operation_lease SET lease_until=clock_timestamp() - interval '1 second'");
            UUID replacement = second.tryAcquire(Kind.POLL, ttl).orElseThrow();
            assertThat(first.renew(old, ttl)).isFalse();
            assertThatThrownBy(() -> transaction.executeWithoutResult(status -> first.lockCurrent(old)))
                    .isInstanceOf(ConflictException.class);
            first.release(old);
            assertThat(second.isCurrent(replacement)).isTrue();
            transaction.executeWithoutResult(status -> second.lockCurrent(replacement));
            second.release(replacement);

            jdbc.execute("CREATE ROLE catalog_snapshot_worker NOLOGIN");
            jdbc.execute("GRANT SELECT ON catalog_operation_lease TO catalog_snapshot_worker");
            jdbc.execute("GRANT UPDATE (catalog_key) ON catalog_operation_lease TO catalog_snapshot_worker");
            transaction.executeWithoutResult(status -> {
                jdbc.execute("SET LOCAL ROLE catalog_snapshot_worker");
                second.lockForSnapshot();
            });
            assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
                jdbc.execute("SET LOCAL ROLE catalog_snapshot_worker");
                jdbc.update("UPDATE catalog_operation_lease SET operation_token=NULL");
            })).isInstanceOf(DataAccessException.class);
        }
    }

    private AnnotationConfigApplicationContext context(DriverManagerDataSource source) {
        var context = new AnnotationConfigApplicationContext();
        context.register(TransactionConfiguration.class);
        context.registerBean(PlatformTransactionManager.class, () -> new DataSourceTransactionManager(source));
        context.registerBean(CatalogOperationLeaseStore.class, () -> new CatalogOperationLeaseStoreImpl(new JdbcTemplate(source)));
        context.refresh();
        return context;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class TransactionConfiguration {}
}
