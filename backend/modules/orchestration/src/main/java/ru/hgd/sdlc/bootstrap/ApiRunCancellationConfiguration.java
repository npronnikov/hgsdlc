package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.support.DebugPublishStopGuard;
import ru.hgd.sdlc.application.execution.support.DebugContinuationGuard;

public class ApiRunCancellationConfiguration {
    @Bean
    ExecutionCancelUseCase apiRunCancellation(OwnedRunStopService stops, DebugPublishStopGuard debugPublish,
            DebugContinuationGuard debugContinuation) {
        return (runId, user) -> stops.requestStop(runId, user, run -> {
            if (run.isDebugMode()) {
                debugContinuation.requireNoPendingGitRestore(run.getId());
            }
            debugPublish.requirePublishNotStarted(run);
        });
    }
}
