package ru.hgd.sdlc.bootstrap;

import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateTxService;
import org.springframework.core.type.AnnotatedTypeMetadata;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.TerminalResult;
import ru.hgd.sdlc.application.externalgate.port.out.LegacyExternalGateCallbackResolution;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateResolutionService;

import java.util.UUID;

@Configuration(proxyBeanMethods = false)
@Conditional(WorkerExecutionMode.PreviousSchema.class)
@Import(ExternalGateTxService.class)
class LegacyExternalGateCallbackConfiguration {
    @Bean
    @Conditional(LocalHttpRole.class)
    LegacyExternalGateCallbackResolution legacyExternalGateCallbackResolution(ExternalGateResolutionService resolver) {
        return new LegacyExternalGateCallbackResolution() {
            @Override
            public void resolveCallback(UUID executionId, TerminalResult terminal, UUID terminalExchangeId) {
                resolver.resolveTerminal(executionId, terminal, "CALLBACK", terminalExchangeId);
            }

            @Override
            public void technicalFailure(UUID executionId, String errorCode, String message) {
                resolver.technicalFailure(executionId, errorCode, message);
            }
        };
    }

    static final class LocalHttpRole implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return ApplicationRole.read(context.getEnvironment()) == ApplicationRole.STANDALONE;
        }
    }
}
