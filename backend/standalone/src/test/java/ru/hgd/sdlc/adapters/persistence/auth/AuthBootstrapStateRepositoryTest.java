package ru.hgd.sdlc.adapters.persistence.auth;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.auth.port.out.AuthBootstrapStateRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.auth.AuthBootstrapStatus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

@SpringBootTest(
        classes = HgdSdlcApplication.class,
        properties = {
                "auth.initialization.mode=none",
                "spring.datasource.url=jdbc:h2:mem:auth_bootstrap_state_test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL"
        })
@ActiveProfiles("test")
@DirtiesContext
class AuthBootstrapStateRepositoryTest {
    @Autowired
    private AuthBootstrapStateRepository repository;

    @Test
    @Transactional
    void migrationCreatesLockablePendingSingleton() {
        var state = repository.lockSingleton().orElseThrow();

        assertEquals(AuthBootstrapStatus.PENDING, state.getStatus());
        assertFalse(state.isComplete());
    }
}
