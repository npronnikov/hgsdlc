package ru.hgd.sdlc.application.auth.initialize;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.adapters.persistence.auth.AuthBootstrapStateJpaRepository;
import ru.hgd.sdlc.adapters.persistence.auth.UserJpaRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.auth.AuthBootstrapState;
import ru.hgd.sdlc.domain.auth.AuthBootstrapStatus;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest(
        classes = HgdSdlcApplication.class,
        properties = {
                "auth.initialization.mode=none"
        }
)
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
class InitialAdminBootstrapConcurrencyTest {
    @Autowired
    private InitialAdminBootstrapService service;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private UserJpaRepository userJpaRepository;
    @Autowired
    private AuthBootstrapStateJpaRepository stateRepository;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void resetBootstrapState() {
        jdbcTemplate.update("delete from user_roles");
        jdbcTemplate.update("delete from sessions");
        jdbcTemplate.update("delete from users");
        jdbcTemplate.update("""
                update auth_bootstrap_state
                set status = 'PENDING', completed_at = null, admin_user_id = null
                where id = 1
                """);
    }

    @Test
    void existingInstallationIsAdoptedWithoutSecret() {
        userRepository.save(existingAdmin());

        assertDoesNotThrow(() -> service.bootstrap(null, () -> {
            throw new AssertionError("secret must not be read");
        }));

        assertEquals(
                AuthBootstrapStatus.ADOPTED_EXISTING,
                stateRepository.findById(AuthBootstrapState.SINGLETON_ID).orElseThrow().getStatus()
        );
        assertEquals(1L, userJpaRepository.count());
    }

    @Test
    void concurrentBootstrapCreatesExactlyOneAdmin() throws Exception {
        var executor = Executors.newFixedThreadPool(2);
        try {
            var start = new CountDownLatch(1);
            Callable<Void> call = () -> {
                start.await();
                service.bootstrap("owner", () -> "customer-secret");
                return null;
            };
            var first = executor.submit(call);
            var second = executor.submit(call);

            start.countDown();
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);

            assertEquals(1L, userJpaRepository.count());
            assertEquals(
                    AuthBootstrapStatus.CREATED,
                    stateRepository.findById(AuthBootstrapState.SINGLETON_ID).orElseThrow().getStatus()
            );
        } finally {
            executor.shutdownNow();
        }
    }

    private User existingAdmin() {
        return User.builder()
                .id(UUID.randomUUID())
                .username("existing-admin")
                .displayName("Existing Admin")
                .globalRole(GlobalRole.ADMIN)
                .role(Role.ADMIN)
                .roles(Set.of(Role.ADMIN))
                .passwordHash("existing-hash")
                .enabled(true)
                .createdAt(Instant.now())
                .build();
    }
}
