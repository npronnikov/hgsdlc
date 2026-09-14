package ru.hgd.sdlc.application.auth.initialize;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.auth.AuthBootstrapProperties;

@Component
@ConditionalOnProperty(
        prefix = "auth.initialization",
        name = "mode",
        havingValue = "bootstrap",
        matchIfMissing = true
)
public class InitialAdminBootstrap implements ApplicationRunner {
    private final InitialAdminBootstrapService service;
    private final AuthBootstrapProperties properties;
    private final PasswordSecretReader secretReader;

    public InitialAdminBootstrap(
            InitialAdminBootstrapService service,
            AuthBootstrapProperties properties,
            PasswordSecretReader secretReader
    ) {
        this.service = service;
        this.properties = properties;
        this.secretReader = secretReader;
    }

    @Override
    public void run(ApplicationArguments args) {
        service.bootstrap(
                properties.getUsername(),
                () -> secretReader.read(properties.getPasswordFile())
        );
    }
}
