package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.rest.runtime.RunCreationController;
import ru.hgd.sdlc.adapters.rest.runtime.RunCreationFacade;
import ru.hgd.sdlc.adapters.rest.runtime.RunCreationMapper;

@Configuration(proxyBeanMethods = false)
@Conditional(ApiAuthConfiguration.PublicHttpRole.class)
@Import({ApiIdempotencyConfiguration.class, RunCreationController.class, RunCreationFacade.class, RunCreationMapper.class})
public class ApiRunCreationConfiguration {
}
