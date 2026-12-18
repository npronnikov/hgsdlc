package ru.hgd.sdlc.adapters.persistence.serverstate;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.serverstate.port.in.ServerMetricStore;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory;
import ru.hgd.sdlc.domain.serverstate.ServerMetricHistory.Sample;
import ru.hgd.sdlc.domain.serverstate.ServerMetricSampleEntity;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

@Transactional
@RequiredArgsConstructor
public class ServerMetricSampleRepositoryImpl implements ServerMetricStore {
    private final ServerMetricSampleJpaRepository repository;

    @PersistenceContext
    private EntityManager entityManager;

    @Override
    public MetricSample save(MetricSample sample) {
        // sampler always inserts fresh rows: persist skips the merge SELECT-by-PK
        entityManager.persist(ServerMetricSampleEntity.builder().id(sample.id()).capturedAt(sample.capturedAt())
                .cpuPercent(sample.cpuPercent()).memUsedBytes(sample.memUsedBytes()).memTotalBytes(sample.memTotalBytes()).build());
        return sample;
    }

    @Override
    public ServerMetricHistory findHistory(String workerId, Instant from, Instant to, int limit) {
        // newest `limit` samples, flipped back to asc for the chart
        List<ServerMetricSampleEntity> samples = new ArrayList<>(
                repository.findByCapturedAtBetweenOrderByCapturedAtDesc(from, to, PageRequest.of(0, limit))
        );
        Collections.reverse(samples);
        return new ServerMetricHistory(null, samples.stream().map(sample -> new Sample(sample.getCapturedAt(), sample.getCpuPercent(),
                sample.getMemUsedBytes(), sample.getMemTotalBytes(), null)).toList(), null);
    }

    @Override
    public int deleteExpired(Instant now, int retentionDays, int limit) {
        Instant capturedAt = now.minus(Duration.ofDays(retentionDays));
        List<UUID> ids = repository.findExpiredIds(capturedAt, PageRequest.of(0, limit));
        if (ids.isEmpty()) {
            return 0;
        }
        return repository.deleteByIdIn(ids);
    }
}
