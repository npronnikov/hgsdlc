package ru.hgd.sdlc.application.auth.initialize;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.adapters.persistence.auth.AuthBootstrapStateJpaRepository;
import ru.hgd.sdlc.adapters.persistence.auth.UserJpaRepository;
import ru.hgd.sdlc.application.auth.AuthBootstrapProperties;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.auth.AuthBootstrapState;
import ru.hgd.sdlc.domain.auth.AuthBootstrapStatus;
import ru.hgd.sdlc.domain.shared.ValidationException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest(
        classes = HgdSdlcApplication.class,
        properties = {
                "auth.initialization.mode=none",
                "spring.datasource.url=jdbc:h2:mem:auth_bootstrap_missing_credentials;DB_CLOSE_DELAY=-1;MODE=PostgreSQL"
        }
)
@ActiveProfiles("test")
@DirtiesContext
class InitialAdminBootstrapMissingCredentialsIntegrationTest {
    @Autowired
    private InitialAdminBootstrapService service;
    @Autowired
    private PasswordSecretReader secretReader;
    @Autowired
    private AuthBootstrapStateJpaRepository stateRepository;
    @Autowired
    private UserJpaRepository userRepository;

    @Test
    void freshInstallationWithoutCredentialsFailsAndStaysPending() {
        AuthBootstrapProperties properties = new AuthBootstrapProperties();
        InitialAdminBootstrap runner = new InitialAdminBootstrap(service, properties, secretReader);

        ValidationException error = assertThrows(
                ValidationException.class,
                () -> runner.run(new DefaultApplicationArguments())
        );

        assertEquals("Username is required", error.getMessage());
        assertEquals(
                AuthBootstrapStatus.PENDING,
                stateRepository.findById(AuthBootstrapState.SINGLETON_ID).orElseThrow().getStatus()
        );
        assertEquals(0L, userRepository.count());
    }
}
