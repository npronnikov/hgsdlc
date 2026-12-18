package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import ru.hgd.sdlc.application.execution.port.in.ExecutionCancelUseCase;
import ru.hgd.sdlc.application.execution.service.OwnedRunStopService;
import ru.hgd.sdlc.application.execution.support.DebugPublishStopGuard;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.UUID;

@Conditional(WorkerExecutionMode.V2Schema.class)
class ApiRunCancellationConfiguration {
    @Bean
    ExecutionCancelUseCase apiRunCancellation(OwnedRunStopService stops, DebugPublishStopGuard debugPublish) {
        return new ExecutionCancelUseCase() {
            @Override
            public RunEntity cancelRun(UUID runId, User user) {
                return cancelRun(runId, user, null);
            }

            @Override
            public RunEntity cancelRun(UUID runId, User user, String comment) {
                return stops.requestStop(runId, user, debugPublish::requirePublishNotStarted, comment);
            }
        };
    }
}
