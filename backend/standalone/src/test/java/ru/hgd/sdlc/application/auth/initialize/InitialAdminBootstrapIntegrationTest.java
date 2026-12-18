package ru.hgd.sdlc.application.auth.initialize;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import ru.hgd.sdlc.adapters.persistence.auth.AuthBootstrapStateJpaRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.AuthBootstrapState;
import ru.hgd.sdlc.domain.auth.AuthBootstrapStatus;
import ru.hgd.sdlc.domain.auth.GlobalRole;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(
        classes = HgdSdlcApplication.class,
        properties = {
                "auth.initialization.mode=bootstrap",
                "auth.bootstrap.username=First_Admin"
        }
)
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class InitialAdminBootstrapIntegrationTest {
    private static final Path PASSWORD_FILE = createPasswordFile();

    @Autowired
    private UserRepository userRepository;
    @Autowired
    private PasswordEncoder passwordEncoder;
    @Autowired
    private AuthBootstrapStateJpaRepository stateRepository;
    @Autowired
    private InitialAdminBootstrapService bootstrapService;

    @DynamicPropertySource
    static void bootstrapProperties(DynamicPropertyRegistry registry) {
        registry.add("auth.bootstrap.password-file", () -> PASSWORD_FILE.toString());
    }

    @Test
    void firstStartCreatesAdminAndLaterStartsNeverReconcileUsers() {
        var admin = userRepository.findByUsername("first_admin").orElseThrow();
        assertEquals(GlobalRole.ADMIN, admin.getGlobalRole());
        assertTrue(admin.isEnabled());
        assertTrue(passwordEncoder.matches("customer-secret", admin.getPasswordHash()));
        assertEquals(
                AuthBootstrapStatus.CREATED,
                stateRepository.findById(AuthBootstrapState.SINGLETON_ID).orElseThrow().getStatus()
        );

        admin.setEnabled(false);
        admin.setPasswordHash("changed-password-hash");
        userRepository.save(admin);

        bootstrapService.bootstrap(null, () -> {
            throw new AssertionError("completed bootstrap must not read credentials");
        });

        var unchanged = userRepository.findByUsername("first_admin").orElseThrow();
        assertFalse(unchanged.isEnabled());
        assertEquals("changed-password-hash", unchanged.getPasswordHash());

        userRepository.delete(unchanged);
        bootstrapService.bootstrap(null, () -> {
            throw new AssertionError("completed bootstrap must not read credentials");
        });

        assertTrue(userRepository.findByUsername("first_admin").isEmpty());
        assertEquals(
                AuthBootstrapStatus.CREATED,
                stateRepository.findById(AuthBootstrapState.SINGLETON_ID).orElseThrow().getStatus()
        );
    }

    private static Path createPasswordFile() {
        try {
            Path file = Files.createTempFile("hgsdlc-initial-admin-", ".secret");
            Files.writeString(file, "customer-secret\n");
            file.toFile().deleteOnExit();
            return file;
        } catch (IOException error) {
            throw new ExceptionInInitializerError(error);
        }
    }
}
