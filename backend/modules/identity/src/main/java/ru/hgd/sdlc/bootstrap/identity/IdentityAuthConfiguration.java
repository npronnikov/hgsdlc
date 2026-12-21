package ru.hgd.sdlc.bootstrap.identity;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.auth.ApiKeyService;
import ru.hgd.sdlc.application.auth.AuthService;
import ru.hgd.sdlc.application.auth.oidc.OidcLoginJournal;
import ru.hgd.sdlc.application.auth.oidc.OidcUserResolver;

@Configuration(proxyBeanMethods = false)
@Import({AuthService.class, ApiKeyService.class, OidcUserResolver.class, OidcLoginJournal.class,
        WorkerIdentityReadConfiguration.class})
public class IdentityAuthConfiguration {
}
