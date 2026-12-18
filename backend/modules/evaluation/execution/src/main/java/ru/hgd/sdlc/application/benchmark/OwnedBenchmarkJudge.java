package ru.hgd.sdlc.application.benchmark;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudgeRepository.Attempt;
import ru.hgd.sdlc.application.benchmark.BenchmarkJudgeOperations.Verified;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudgeRepository.Claim;
import ru.hgd.sdlc.application.benchmark.OwnedBenchmarkJudgeRepository.Pending;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.AcpProcessLifecyclePort;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessCancelledException;
import ru.hgd.sdlc.application.scheduling.WorkerSchedulerFence;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;

@Component
@RequiredArgsConstructor
@Conditional(WorkerExecutionMode.V2Schema.class)
public class OwnedBenchmarkJudge {
    private static final Logger log = LoggerFactory.getLogger(OwnedBenchmarkJudge.class);
    private final ObjectProvider<WorkerRegistrationSession> registration;
    private final ObjectProvider<RunActivityRegistry> activities;
    private final OwnedBenchmarkJudgeRepository claims;
    private final BenchmarkWorkDispatcher work;
    private final AcpProcessLifecyclePort acp;
    private final BenchmarkJudgeOperations operations;

    public void tick() {
        var local = registration.getIfAvailable();
        if (local == null || !local.acceptsWork()) {
            return;
        }
        var pending = claims.pending(local.identity().workerId());
        acp.setBenchmarkJudgePending(!pending.isEmpty());
        for (var item : pending) {
            WorkerSchedulerFence.nextItem();
            work.submit(item.caseId(), true, () -> evaluate(local, item));
        }
    }

    private void evaluate(WorkerRegistrationSession local, Pending item) {
        if (!local.acceptsWork() || !acp.reserveBenchmarkSlot(item.caseId())) {
            return;
        }
        try (var writer = activities.getObject().enterWriter(item.caseId())) {
            evaluateClaim(local, item);
        } catch (RunWorkerUnavailableException | RunActivityRegistry.RunStoppingException paused) {
            log.debug("Benchmark Judge deferred for case {}", item.caseId());
        } catch (RuntimeException failure) {
            log.warn("Benchmark Judge interrupted for case {}", item.caseId(), failure);
        } finally {
            acp.releaseBenchmarkSlot(item.caseId());
        }
    }

    private void evaluateClaim(WorkerRegistrationSession local, Pending item) {
        var claim = claims.claim(item, local.identity()).orElse(null);
        if (claim == null) {
            return;
        }
        Runnable requireCurrent = () -> {
            if (Thread.currentThread().isInterrupted() || !local.acceptsWork() || !claims.isCurrent(claim)) {
                throw new RunWorkerUnavailableException("The benchmark Judge claim is no longer current");
            }
        };
        var verified = verifyOrFail(claim, null, requireCurrent);
        if (verified == null) {
            return;
        }

        var attempt = claims.startAttempt(claim);
        requireCurrent.run();
        var result = operations.execute(claim, attempt, verified, requireCurrent);
        // Keep the claim and writer permit until the supervisor confirms ACP and its children exited.
        acp.stop(item.caseId(), "Final Judge attempt finished");
        requireCurrent.run();
        // A native tool launched by the agent can bypass ACP's file API.
        if (result.valid() && verifyOrFail(claim, attempt, requireCurrent) == null) {
            return;
        }
        claims.finish(claim, attempt, result);
    }

    private Verified verifyOrFail(Claim claim, Attempt attempt, Runnable requireCurrent) {
        requireCurrent.run();
        try {
            return operations.verifyEvidence(claim, requireCurrent);
        } catch (ProcessCancelledException cancelled) {
            throw new RunWorkerUnavailableException("The benchmark Judge evidence check was interrupted");
        } catch (IOException | IllegalArgumentException | ValidationException invalid) {
            requireCurrent.run();
            log.warn("Benchmark Judge evidence unavailable for case {}", claim.caseId(), invalid);
            claims.evidenceFailed(claim, attempt,
                    invalid.getMessage() == null ? "Frozen Judge evidence is unavailable" : invalid.getMessage());
            return null;
        }
    }

}
