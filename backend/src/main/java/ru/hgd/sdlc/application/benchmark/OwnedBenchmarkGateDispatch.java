package ru.hgd.sdlc.application.benchmark;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.shared.ConflictException;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = {"hgsdlc.worker.enabled", "hgsdlc.worker.schema-v2.enabled"}, havingValue = "true")
@Import(OwnedBenchmarkGateApproval.class)
public class OwnedBenchmarkGateDispatch {
    private static final Logger log = LoggerFactory.getLogger(OwnedBenchmarkGateDispatch.class);

    private final ObjectProvider<WorkerRegistrationSession> registration;
    private final BenchmarkGateOwnership cases;
    private final OwnedBenchmarkGateApproval approvals;

    @Scheduled(fixedDelayString = "${benchmark.dispatch-interval-ms:5000}",
            initialDelayString = "${benchmark.dispatch-initial-delay-ms:15000}")
    public void tick() {
        var local = registration.getIfAvailable();
        if (local == null || !local.acceptsWork()) {
            return;
        }
        for (var target : cases.pending(local.identity().workerId())) {
            if (!local.acceptsWork()) {
                return;
            }
            try {
                if (target.kind() == GateKind.HUMAN_APPROVAL) {
                    approvals.accept(target, local.identity());
                } else {
                    cases.requestAssistance(target, local.identity());
                }
            } catch (ConflictException | RunWorkerUnavailableException stale) {
                log.debug("Benchmark Gate {} changed before owner processing", target.gateId());
            } catch (RuntimeException failure) {
                log.warn("Benchmark Gate {} processing failed ({})", target.gateId(),
                        failure.getClass().getSimpleName());
            }
        }
    }
}
