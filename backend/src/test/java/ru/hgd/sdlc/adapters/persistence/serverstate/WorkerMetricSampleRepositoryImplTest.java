package ru.hgd.sdlc.adapters.persistence.serverstate;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.domain.serverstate.ServerMetricSampleEntity;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class WorkerMetricSampleRepositoryImplTest {
    @Test
    void replacedWorkerCannotWriteOrPruneSamples() {
        var dataSource = new DriverManagerDataSource("jdbc:h2:mem:worker-metrics-" + UUID.randomUUID()
                + ";DB_CLOSE_DELAY=-1;MODE=PostgreSQL", "sa", "");
        var jdbc = new JdbcTemplate(dataSource);
        try {
            jdbc.execute("CREATE TABLE run_workers (worker_id text PRIMARY KEY, incarnation_id uuid, state text)");
            jdbc.execute("""
                    CREATE TABLE worker_metric_samples (
                        id uuid PRIMARY KEY, captured_at timestamp with time zone, cpu_percent double precision,
                        mem_used_bytes bigint, mem_total_bytes bigint, worker_id text, incarnation_id uuid
                    )
                    """);
            var worker = new Identity("worker-1", UUID.randomUUID());
            jdbc.update("INSERT INTO run_workers VALUES (?, ?, 'READY')", worker.workerId(), worker.incarnationId());
            var repository = new WorkerMetricSampleRepositoryImpl(mock(ServerMetricSampleJpaRepository.class),
                    jdbc, () -> worker);
            var transaction = new TransactionTemplate(new JdbcTransactionManager(dataSource));
            var recorded = sample();
            transaction.executeWithoutResult(status -> repository.save(recorded));
            assertThat(jdbc.queryForObject("SELECT incarnation_id FROM worker_metric_samples WHERE id = ?",
                    UUID.class, recorded.getId())).isEqualTo(worker.incarnationId());
            assertThat(jdbc.queryForObject("SELECT worker_id FROM worker_metric_samples WHERE id = ?",
                    String.class, recorded.getId())).isEqualTo(worker.workerId());

            jdbc.update("UPDATE run_workers SET incarnation_id = ? WHERE worker_id = ?", UUID.randomUUID(),
                    worker.workerId());
            transaction.executeWithoutResult(status -> {
                repository.save(sample());
                assertThat(repository.deleteByCapturedAtBefore(Instant.now(), 10)).isZero();
            });
            assertThat(jdbc.queryForList("SELECT id FROM worker_metric_samples", UUID.class))
                    .containsExactly(recorded.getId());
        } finally {
            jdbc.execute("SHUTDOWN");
        }
    }

    private static ServerMetricSampleEntity sample() {
        return ServerMetricSampleEntity.builder().id(UUID.randomUUID()).capturedAt(Instant.now().minusSeconds(10))
                .memUsedBytes(15).memTotalBytes(30).build();
    }
}
