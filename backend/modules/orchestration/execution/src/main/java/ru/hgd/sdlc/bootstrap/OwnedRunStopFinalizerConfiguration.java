package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.application.execution.RunRecoveryTxService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedGateInputRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.service.OwnedGateStopObservation;
import ru.hgd.sdlc.application.execution.service.OwnedGateStopFinalization;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopFinalizer;

/** Composes owner-managed stop transitions; the runtime role condition belongs to the importing Worker. */
public class OwnedRunStopFinalizerConfiguration {
    @Bean
    OwnedRunStopFinalizer ownedRunStopFinalizer(RunWorkerQueueRepository queue, ExecutionRunRepository runs,
            OwnedGateInputRepository inputs, OwnedGateStopObservation observation, OwnedGateStopFinalization gates,
            RunRecoveryTxService state, PlatformTransactionManager transactions) {
        return new OwnedRunStopFinalizer(queue, runs, inputs, observation::observeForStop,
                gates::finishStoppedCommand, state::completeOwnedStop, transactions);
    }
}
