package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.support.DebugPublishStopGuard;
import ru.hgd.sdlc.application.execution.support.DebugContinuationGuard;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.UUID;

public class ApiRunCancellationConfiguration {
    @Bean
    ExecutionCancelUseCase apiRunCancellation(OwnedRunStopService stops, DebugPublishStopGuard debugPublish,
            DebugContinuationGuard debugContinuation) {
        return new ExecutionCancelUseCase() {
            @Override
            public RunEntity cancelRun(UUID runId, User user) {
                return cancelRun(runId, user, null);
            }

            @Override
            public RunEntity cancelRun(UUID runId, User user, String comment) {
                return stops.requestStop(runId, user, run -> {
                    if (run.isDebugMode()) {
                        debugContinuation.requireNoPendingGitRestore(run.getId());
                    }
                    debugPublish.requirePublishNotStarted(run);
                }, comment);
            }
        };
    }
}
