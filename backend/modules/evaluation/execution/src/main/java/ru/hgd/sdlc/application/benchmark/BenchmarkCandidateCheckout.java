package ru.hgd.sdlc.application.benchmark;

import ru.hgd.sdlc.application.execution.port.in.BenchmarkSourceRuns.Source;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/** Prepares candidate checkouts under the owner-local claim. */
public interface BenchmarkCandidateCheckout {
    Map<String, String> prepare(Identity owner, Source source, Source candidate, String frozenManifestJson,
                                List<String> aliases, Runnable requireCurrentClaim) throws IOException;
}
