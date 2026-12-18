package ru.hgd.sdlc.adapters.persistence.serverstate;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.serverstate.port.in.ServerMetricStore;
import ru.hgd.sdlc.application.serverstate.port.in.ServerMetricStore.MetricSample;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.serverstate.ServerMetricSampleEntity;

import java.time.Duration;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
class ServerMetricSampleRepositoryImplTest {
    @Autowired
    private ServerMetricStore repository;

    @Autowired
    private ServerMetricSampleJpaRepository jpaRepository;

    @Autowired
    private SystemSettingStore settingStore;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        jdbcTemplate.execute("DELETE FROM server_metric_samples");
        // live sampler must not prune the aged rows this test inserts
        settingStore.updateServerMetricRetentionDays(90, "test");
    }

    @Test
    void savePersistsNewSample() {
        Instant now = Instant.now();
        ServerMetricSampleEntity sample = sample(now.minus(Duration.ofMinutes(5)), 42.5);

        repository.save(new MetricSample(sample.getId(), sample.getCapturedAt(), sample.getCpuPercent(),
                sample.getMemUsedBytes(), sample.getMemTotalBytes()));

        Assertions.assertTrue(jpaRepository.existsById(sample.getId()));
    }

    @Test
    void deleteExpiredRemovesAtMostLimitRowsPerCall() {
        Instant cutoff = Instant.now().minus(Duration.ofDays(8));
        for (int i = 0; i < 8; i++) {
            jpaRepository.save(sample(cutoff.minusSeconds(8 - i), (double) i));
        }
        ServerMetricSampleEntity kept = sample(Instant.now(), 1.0);
        jpaRepository.save(kept);

        Assertions.assertEquals(3, repository.deleteExpired(cutoff.plus(Duration.ofDays(7)), 7, 3));
        Assertions.assertEquals(3, repository.deleteExpired(cutoff.plus(Duration.ofDays(7)), 7, 3));
        Assertions.assertEquals(2, repository.deleteExpired(cutoff.plus(Duration.ofDays(7)), 7, 3));
        Assertions.assertEquals(0, repository.deleteExpired(cutoff.plus(Duration.ofDays(7)), 7, 3));

        Assertions.assertTrue(jpaRepository.existsById(kept.getId()));
    }

    private ServerMetricSampleEntity sample(Instant capturedAt, Double cpuPercent) {
        return ServerMetricSampleEntity.builder()
                .id(UUID.randomUUID())
                .capturedAt(capturedAt)
                .cpuPercent(cpuPercent)
                .memUsedBytes(7_000L)
                .memTotalBytes(16_000L)
                .build();
    }
}
