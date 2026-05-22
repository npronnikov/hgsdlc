package ru.hgd.sdlc.adapters.persistence.serverstate;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSampleRepository;
import ru.hgd.sdlc.application.settings.SystemSettingStore;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.serverstate.ServerMetricSampleEntity;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
class ServerMetricSampleRepositoryImplTest {
    @Autowired
    private ServerMetricSampleRepository repository;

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

        repository.save(sample);

        Assertions.assertTrue(jpaRepository.existsById(sample.getId()));
    }

    @Disabled
    @Test
    void findReturnsNewestLimitedSamplesInAscOrder() {
        Instant oldest = Instant.now().minus(Duration.ofHours(1));
        for (int i = 0; i < 5; i++) {
            jpaRepository.save(sample(oldest.plusSeconds(i), (double) i));
        }

        List<ServerMetricSampleEntity> found = repository.findByCapturedAtBetweenOrderByCapturedAtAsc(
                oldest, oldest.plusSeconds(4), 3);

        Assertions.assertEquals(
                List.of(oldest.plusSeconds(2), oldest.plusSeconds(3), oldest.plusSeconds(4)),
                found.stream().map(ServerMetricSampleEntity::getCapturedAt).toList());
    }

    @Test
    void deleteByCapturedAtBeforeRemovesAtMostLimitRowsPerCall() {
        Instant cutoff = Instant.now().minus(Duration.ofDays(8));
        for (int i = 0; i < 8; i++) {
            jpaRepository.save(sample(cutoff.minusSeconds(8 - i), (double) i));
        }
        ServerMetricSampleEntity kept = sample(Instant.now(), 1.0);
        jpaRepository.save(kept);

        Assertions.assertEquals(3, repository.deleteByCapturedAtBefore(cutoff, 3));
        Assertions.assertEquals(3, repository.deleteByCapturedAtBefore(cutoff, 3));
        Assertions.assertEquals(2, repository.deleteByCapturedAtBefore(cutoff, 3));
        Assertions.assertEquals(0, repository.deleteByCapturedAtBefore(cutoff, 3));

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
