package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.bootstrap.api.ApiModuleConfiguration;
import ru.hgd.sdlc.bootstrap.api.ApiOwnerTransportConfiguration;

@Configuration(proxyBeanMethods = false)
@EnableAutoConfiguration
@Import({RuntimeCompositionConfiguration.class, RuntimeStartupConfiguration.class,
        ApiModuleConfiguration.class, ApiOwnerTransportConfiguration.class})
public class ApiApplication {
    public static void main(String[] args) {
        RoleApplication.run(ApiApplication.class, ApplicationRole.API, args);
    }
}
