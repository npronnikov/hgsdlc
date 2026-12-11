package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.externalgate.ExternalGateCallbackController;

@Configuration(proxyBeanMethods = false)
@Conditional(ApiAuthConfiguration.PublicHttpRole.class)
@Import({ExternalGateCallbackConfiguration.class, ExternalGateCallbackController.class})
public class ApiExternalGateCallbackConfiguration {
}
