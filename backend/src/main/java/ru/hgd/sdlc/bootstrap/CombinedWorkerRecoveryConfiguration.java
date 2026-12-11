package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.service.OwnedRunRecoveryState;
import ru.hgd.sdlc.domain.execution.RunStatus;

@Configuration(proxyBeanMethods = false)
@Conditional(RuntimeRole.class)
public class CombinedWorkerRecoveryConfiguration {
    @Bean
    OwnedRunRecoveryState ownedRunRecoveryState(RunStateTxService state) {
        return new OwnedRunRecoveryState() {
            @Override
            public boolean releaseOwnedRetryReservation(RunWork work) {
                return state.releaseOwnedRetryReservation(work);
            }

            @Override
            public boolean reconcileInterruptedOwnedExecution(RunWork work, RunStatus interruptedStatus) {
                return state.reconcileInterruptedOwnedExecution(work, interruptedStatus);
            }

            @Override
            public void reconcileShutdownOwnedExecution(RunWork work) {
                state.reconcileShutdownOwnedExecution(work);
            }
        };
    }
}
