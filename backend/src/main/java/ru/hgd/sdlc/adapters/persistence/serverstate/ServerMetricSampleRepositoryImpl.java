package ru.hgd.sdlc.adapters.persistence.serverstate;

import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.serverstate.port.out.ServerMetricSampleRepository;
import ru.hgd.sdlc.domain.serverstate.ServerMetricSampleEntity;

import java.time.Instant;
import java.util.List;

@Transactional
@RequiredArgsConstructor
public class ServerMetricSampleRepositoryImpl implements ServerMetricSampleRepository {
    private final ServerMetricSampleJpaRepository repository;

    @Override
    public ServerMetricSampleEntity save(ServerMetricSampleEntity sample) {
        return repository.save(sample);
    }

    @Override
    public List<ServerMetricSampleEntity> findByCapturedAtBetweenOrderByCapturedAtAsc(Instant from, Instant to) {
        return repository.findByCapturedAtBetweenOrderByCapturedAtAsc(from, to);
    }

    @Override
    public void deleteByCapturedAtBefore(Instant capturedAt) {
        repository.deleteByCapturedAtBefore(capturedAt);
    }
}
