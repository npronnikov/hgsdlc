package ru.hgd.sdlc.application.benchmark;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Import;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.scheduling.SchedulerLeaseLostException;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerFence;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.shared.ConflictException;

@Component
@RequiredArgsConstructor
@Import(OwnedBenchmarkGateApproval.class)
public class OwnedBenchmarkGateDispatch {
    private static final Logger log = LoggerFactory.getLogger(OwnedBenchmarkGateDispatch.class);

    private final WorkerRegistrationSession registration;
    private final BenchmarkGateOwnership cases;
    private final OwnedBenchmarkGateApproval approvals;

    public void tick() {
        var local = registration;
        if (!local.acceptsWork()) {
            return;
        }
        for (var target : cases.pending(local.identity().workerId())) {
            WorkerSchedulerFence.nextItem();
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
            } catch (SchedulerLeaseLostException stale) {
                throw stale;
            } catch (RuntimeException failure) {
                log.warn("Benchmark Gate {} processing failed ({})", target.gateId(),
                        failure.getClass().getSimpleName());
            }
        }
    }
}
