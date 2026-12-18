package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.externalgate.JdkExternalHttpTransport;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalGateSecretRepositoryImpl;
import ru.hgd.sdlc.adapters.persistence.externalgate.ExternalGateSecretStoreConfig;
import ru.hgd.sdlc.adapters.rest.externalgate.ExternalGateAdapterController;
import ru.hgd.sdlc.adapters.rest.externalgate.ExternalGateProviderController;
import ru.hgd.sdlc.application.externalgate.service.ExternalAdapterConfigService;

@Import({ExternalGateAdapterController.class, ExternalGateProviderController.class, ExternalAdapterConfigService.class,
        ExternalGateSecretRepositoryImpl.class, ExternalGateSecretStoreConfig.class, JdkExternalHttpTransport.class})
public class ApiExternalAdapterConfiguration {
}
