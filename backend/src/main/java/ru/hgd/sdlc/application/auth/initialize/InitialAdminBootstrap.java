package ru.hgd.sdlc.application.auth.initialize;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.auth.AuthBootstrapProperties;

@Component
@ConditionalOnProperty(
        prefix = "auth.initialization",
        name = "mode",
        havingValue = "bootstrap",
        matchIfMissing = true
)
public class InitialAdminBootstrap implements SmartLifecycle {
    private final InitialAdminBootstrapService service;
    private final AuthBootstrapProperties properties;
    private final PasswordSecretReader secretReader;
    private volatile boolean running;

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
    public void start() {
        service.bootstrap(
                properties.getUsername(),
                () -> secretReader.read(properties.getPasswordFile())
        );
        running = true;
    }

    @Override
    public void stop() {
        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return Integer.MIN_VALUE;
    }
}
