package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalAdapterConfigRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalGateCallbackRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalGateExchangeRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalGateExecutionRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.OwnedExternalGateCallbackRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.RunExternalGateBindingRepositoryImpl;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateCallbackService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateCallbackTokenService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateExchangeJournal;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateProviderRegistry;

@Configuration(proxyBeanMethods = false)
@Import({ExternalGateCallbackService.class, ExternalGateExchangeJournal.class, ExternalGateProperties.class,
        ExternalGateCallbackTokenService.class, ExternalGateProviderRegistry.class,
        ExternalGateExecutionRepositoryImpl.class, ExternalGateExchangeRepositoryImpl.class,
        ExternalGateCallbackRepositoryImpl.class, OwnedExternalGateCallbackRepositoryImpl.class,
        RunExternalGateBindingRepositoryImpl.class, ExternalAdapterConfigRepositoryImpl.class})
public class ExternalGateCallbackConfiguration {
}
