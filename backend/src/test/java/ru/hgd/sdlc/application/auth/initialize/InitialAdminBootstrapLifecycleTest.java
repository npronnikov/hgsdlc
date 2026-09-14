package ru.hgd.sdlc.application.auth.initialize;

import org.junit.jupiter.api.Test;
import org.springframework.context.SmartLifecycle;
import ru.hgd.sdlc.application.auth.AuthBootstrapProperties;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class InitialAdminBootstrapLifecycleTest {
    @Test
    void runsBeforeTheEmbeddedWebServerLifecycle() {
        InitialAdminBootstrap bootstrap = new InitialAdminBootstrap(
                mock(InitialAdminBootstrapService.class),
                new AuthBootstrapProperties(),
                mock(PasswordSecretReader.class)
        );

        SmartLifecycle lifecycle = assertInstanceOf(SmartLifecycle.class, bootstrap);
        assertTrue(lifecycle.getPhase() < Integer.MAX_VALUE - 1);
    }
}
