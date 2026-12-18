package ru.hgd.sdlc.application.auth.initialize;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.adapters.persistence.auth.AuthBootstrapStateJpaRepository;
import ru.hgd.sdlc.adapters.persistence.auth.UserJpaRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.auth.AuthBootstrapState;
import ru.hgd.sdlc.domain.auth.AuthBootstrapStatus;

import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(
        classes = HgdSdlcApplication.class,
        properties = "auth.initialization.mode=none"
)
@ActiveProfiles({"test", "test-v2"})
@DirtiesContext
class InitialAdminBootstrapPostgresConcurrencyTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @TempDir
    static Path workspace;

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("hgsdlc.worker.workspace-root", workspace::toString);
    }

    @Autowired
    private InitialAdminBootstrapService service;
    @Autowired
    private UserJpaRepository userRepository;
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
    void postgresRowLockSerializesConcurrentBootstrap() throws Exception {
        var executor = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            Callable<Void> bootstrap = () -> {
                start.await();
                service.bootstrap("owner", () -> "customer-secret");
                return null;
            };
            var first = executor.submit(bootstrap);
            var second = executor.submit(bootstrap);

            start.countDown();
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);

            assertEquals(1L, userRepository.count());
            assertEquals(
                    AuthBootstrapStatus.CREATED,
                    stateRepository.findById(AuthBootstrapState.SINGLETON_ID).orElseThrow().getStatus()
            );
        } finally {
            executor.shutdownNow();
        }
    }
}
