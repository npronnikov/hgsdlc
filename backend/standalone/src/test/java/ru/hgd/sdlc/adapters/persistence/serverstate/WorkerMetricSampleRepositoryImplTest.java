package ru.hgd.sdlc.adapters.persistence.serverstate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.serverstate.port.in.ServerMetricStore;
import ru.hgd.sdlc.application.serverstate.port.in.ServerMetricStore.MetricSample;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class WorkerMetricSampleRepositoryImplTest {
    @Autowired private ServerMetricStore repository;
    @Autowired private WorkerRegistrationSession worker;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        jdbc.execute("DELETE FROM worker_metric_samples");
    }

    @Test
    void savePersistsNewSampleForCurrentIncarnation() {
        var sample = repository.save(new MetricSample(UUID.randomUUID(), Instant.EPOCH, 42.5, 7000, 16000));
        assertThatThrownBy(() -> repository.findHistory(null,
                sample.capturedAt().minusSeconds(1), sample.capturedAt().plusSeconds(1), 10))
                .isInstanceOf(ValidationException.class).hasMessage("worker_id must contain between 1 and 160 characters");
        assertThat(jdbc.queryForObject("SELECT worker_id FROM worker_metric_samples WHERE id=?", String.class,
                sample.id())).isEqualTo(worker.identity().workerId());
        assertThat(jdbc.queryForObject("SELECT incarnation_id FROM worker_metric_samples WHERE id=?", UUID.class,
                sample.id())).isEqualTo(worker.identity().incarnationId());
        var row = jdbc.queryForMap("SELECT cpu_percent, mem_used_bytes, mem_total_bytes FROM worker_metric_samples WHERE id=?",
                sample.id());
        assertThat(row.values()).containsExactly(42.5, 7000L, 16000L);
        assertThat(sample.capturedAt()).isAfter(Instant.EPOCH);
    }

    @Test
    void schedulerPruningRemovesAtMostLimitRowsPerCallAndKeepsRecentSample() {
        var current = jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class);
        for (int i = 0; i < 8; i++) {
            insert(UUID.randomUUID(), current.minusDays(8).minusSeconds(8 - i), (double) i);
        }
        UUID kept = UUID.randomUUID();
        insert(kept, current, 1.0);
        assertThat(repository.deleteExpired(Instant.now(), 7, 3)).isZero();
        assertThat(repository.deleteExpiredForScheduler(Instant.now(), 7, 3)).isEqualTo(3);
        assertThat(repository.deleteExpiredForScheduler(Instant.now(), 7, 3)).isEqualTo(3);
        assertThat(repository.deleteExpiredForScheduler(Instant.now(), 7, 3)).isEqualTo(2);
        assertThat(repository.deleteExpiredForScheduler(Instant.now(), 7, 3)).isZero();
        assertThat(jdbc.queryForList("SELECT id FROM worker_metric_samples", UUID.class)).containsExactly(kept);
    }

    private void insert(UUID id, OffsetDateTime capturedAt, double cpu) {
        jdbc.update("""
                INSERT INTO worker_metric_samples (id, captured_at, cpu_percent, mem_used_bytes, mem_total_bytes,
                    worker_id, incarnation_id) VALUES (?, ?, ?, ?, ?, ?, ?)
                """, id, capturedAt, cpu, 7000L, 16000L, worker.identity().workerId(), worker.identity().incarnationId());
    }
}
