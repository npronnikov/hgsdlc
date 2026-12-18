package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.type.AnnotatedTypeMetadata;
import ru.hgd.sdlc.adapters.rest.auth.AuthConfigController;
import ru.hgd.sdlc.adapters.rest.auth.AuthController;
import ru.hgd.sdlc.adapters.rest.auth.AuthRestMapper;
import ru.hgd.sdlc.application.auth.RoleCatalogService;

@Configuration(proxyBeanMethods = false)
@Conditional(ApiAuthConfiguration.PublicHttpRole.class)
@Import({AuthConfigController.class, AuthController.class, AuthRestMapper.class, RoleCatalogService.class})
public class ApiAuthConfiguration {
    public static class PublicHttpRole implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return ApplicationRole.read(context.getEnvironment()) != ApplicationRole.WORKER;
        }
    }
}
