package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalAdapterConfigRepositoryImpl;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateCallbackTokenService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateProviderRegistry;

@Import({ExternalGateProperties.class, ExternalGateCallbackTokenService.class, ExternalGateProviderRegistry.class,
        ExternalAdapterConfigRepositoryImpl.class})
public class IntegrationExternalGateConfiguration {
}
