package ru.hgd.sdlc.application.benchmark;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.in.BenchmarkSourceRuns.Source;

import java.util.List;

public interface BenchmarkLocalSourceReader {
    BenchmarkSourceHealth inspect(Source run, List<String> aliases, Identity owner);
}
