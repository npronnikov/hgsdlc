package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.bootstrap.api.ApiModuleConfiguration;

@Configuration(proxyBeanMethods = false)
@EnableAutoConfiguration
@Import({RuntimeCompositionConfiguration.class, RuntimeStartupConfiguration.class,
        ApiModuleConfiguration.class, ApiGateCommandConfiguration.class})
public class ApiApplication {
    public static void main(String[] args) {
        RoleApplication.run(ApiApplication.class, ApplicationRole.API, args);
    }
}
