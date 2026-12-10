package ru.hgd.sdlc.application.benchmark;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

import java.util.List;
import java.util.UUID;

public interface BenchmarkSourceReader {
    BenchmarkBasketService.Health inspectSource(UUID runId, Identity expectedOwner, long sourceVersion,
            List<String> aliases, String authorization);
}
