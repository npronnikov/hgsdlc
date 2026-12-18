package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.application.execution.port.in.RunContinuationUseCase;
import ru.hgd.sdlc.application.execution.result.RuntimeViews.RunView;
import ru.hgd.sdlc.application.execution.service.RuntimeCommandService;
import ru.hgd.sdlc.application.execution.service.RuntimeViewMapper;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

/** Adapts the old-schema test fixture to the same detached controller contract. */
@Configuration(proxyBeanMethods = false)
@Conditional({WorkerExecutionMode.PreviousSchema.class, ApiAuthConfiguration.PublicHttpRole.class})
class HistoricalRunContinuationConfiguration {
    @Bean
    RunContinuationUseCase historicalRunContinuation(RuntimeCommandService runtime) {
        return new RunContinuationUseCase() {
            @Override
            public RunView resumeRun(UUID runId, User user, String authorization) {
                return RuntimeViewMapper.run(runtime.resumeRun(runId, user, authorization));
            }

            @Override
            public RunView retryRunAndDispatch(UUID runId, User user, String authorization) {
                return RuntimeViewMapper.run(runtime.retryRunAndDispatch(runId, user, authorization));
            }

            @Override
            public RunView recoverCrashedRun(UUID runId, User user, String authorization) {
                return RuntimeViewMapper.run(runtime.recoverCrashedRun(runId, user, authorization));
            }

            @Override
            public RunView retryPublish(UUID runId, User user, String authorization) {
                return RuntimeViewMapper.run(runtime.retryPublish(runId, user, authorization));
            }
        };
    }
}
