package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalGateExecutionRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.OwnedExternalGateCallbackRepositoryImpl;
import ru.hgd.sdlc.application.execution.RunRecoveryTxService;

@Configuration(proxyBeanMethods = false)
@Import({RunRecoveryTxService.class, ExternalGateExecutionRepositoryImpl.class,
        OwnedExternalGateCallbackRepositoryImpl.class})
public class OwnedRunRecoveryConfiguration {
}
