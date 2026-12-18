package ru.hgd.sdlc.application.benchmark;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceRepository.Case;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkEvidenceRepository.Claim;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessCancelledException;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerFence;

import java.io.IOException;
import java.util.UUID;


/** Claims and coordinates evidence collection for the registered Worker. */
@Service
@RequiredArgsConstructor
@Conditional(WorkerExecutionMode.V2Schema.class)
public class OwnedBenchmarkEvidenceService {
    private static final Logger log = LoggerFactory.getLogger(OwnedBenchmarkEvidenceService.class);

    private final OwnedBenchmarkEvidenceRepository evidence;
    private final ObjectProvider<WorkerRegistrationSession> registration;
    private final ObjectProvider<RunActivityRegistry> activities;
    private final BenchmarkWorkDispatcher dispatcher;
    private final BenchmarkEvidenceCollector collector;


    public void collectPending() {
        var local = registration.getIfAvailable();
        if (local == null || !local.acceptsWork()) {
            return;
        }
        var pending = evidence.pending(local.identity().workerId());
        for (Case item : pending) {
            WorkerSchedulerFence.nextItem();
            if (!local.acceptsWork()) return;
            dispatcher.submit(item.id(), false, () -> collectIfReady(local, item));
        }
    }

    private void collectIfReady(WorkerRegistrationSession local, Case item) {
        if (!local.acceptsWork()) return;
        try (var writer = activities.getObject().enterWriter(item.id())) {
            Claim claim = new Claim(item, local.identity(), UUID.randomUUID());
            if (!evidence.claim(claim)) return;
            try {
                collect(local, claim);
            } catch (RunWorkerUnavailableException | RunActivityRegistry.RunStoppingException | ProcessCancelledException stopped) {
                log.debug("Benchmark evidence deferred for case {}", item.id());
            } catch (IOException | RuntimeException failure) {
                log.warn("Benchmark evidence failed for case {} ({})", item.id(), failure.getClass().getSimpleName());
                if (!Thread.currentThread().isInterrupted() && local.acceptsWork()) evidence.fail(claim, failure.getMessage());
            }
        } catch (RunActivityRegistry.RunStoppingException stopped) {
            log.debug("Benchmark evidence deferred for case {}", item.id());
        }
    }

    private void collect(WorkerRegistrationSession local, Claim claim) throws IOException {
        Runnable requireCurrent = () -> {
            if (Thread.currentThread().isInterrupted() || !local.acceptsWork() || !evidence.isCurrent(claim)) {
                throw new RunWorkerUnavailableException("The benchmark evidence claim is no longer current");
            }
        };
        collector.collect(claim, requireCurrent);
    }
}
