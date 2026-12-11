package ru.hgd.sdlc.application.benchmark;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.List;

public interface BenchmarkLocalSourceReader {
    BenchmarkSourceHealth inspect(RunEntity run, List<String> aliases, Identity owner);
}
