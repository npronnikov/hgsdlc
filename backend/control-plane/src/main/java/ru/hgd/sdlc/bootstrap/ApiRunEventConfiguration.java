package ru.hgd.sdlc.bootstrap;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import ru.hgd.sdlc.adapters.rest.dashboard.OverviewRestMapper;
import ru.hgd.sdlc.adapters.rest.events.RunEventStreamController;
import ru.hgd.sdlc.adapters.rest.events.RunEventSubscriptions;
import ru.hgd.sdlc.adapters.rest.events.RunStreamAccess;
import ru.hgd.sdlc.application.auth.oidc.OidcUserResolver;
import ru.hgd.sdlc.application.auth.port.in.AuthQueryUseCase;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.project.port.in.ProjectAccess;
import ru.hgd.sdlc.application.dashboard.port.in.OverviewQueryUseCase;
import ru.hgd.sdlc.application.execution.port.in.RunEventProjectionQuery;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.eventstream.BoundedSseHub;
import ru.hgd.sdlc.eventstream.RunEventFeed;

@Configuration(proxyBeanMethods = false)
@Conditional(ApiAuthConfiguration.PublicHttpRole.class)
@Import({RunEventProjectionConfiguration.class, RunEventStreamController.class})
public class ApiRunEventConfiguration {
    @Bean(destroyMethod = "close")
    RunStreamAccess runStreamAccess(AuthQueryUseCase auth, AuthorizationService authorization, ProjectAccess projectAccess,
                                    ObjectProvider<JwtDecoder> jwtDecoder, OidcUserResolver oidc,
                                    WorkerSettingQueries settings) {
        return new RunStreamAccess(auth, authorization, projectAccess, jwtDecoder, oidc, settings);
    }

    @Bean(destroyMethod = "close")
    RunEventSubscriptions runEventSubscriptions(RunEventFeed feed, BoundedSseHub hub, RunEventProjectionQuery query,
                                                OverviewQueryUseCase overview, OverviewRestMapper mapper) {
        return new RunEventSubscriptions(feed, hub, query, overview, mapper);
    }
}
