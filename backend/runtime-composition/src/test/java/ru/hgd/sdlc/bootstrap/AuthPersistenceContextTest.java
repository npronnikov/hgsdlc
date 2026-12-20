package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.auth.port.out.ApiKeyRepository;
import ru.hgd.sdlc.application.auth.port.out.AuthBootstrapStateRepository;
import ru.hgd.sdlc.application.auth.port.out.AuthSessionRepository;
import ru.hgd.sdlc.application.auth.port.out.IdentityLinkRepository;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.domain.auth.AuthBootstrapStatus;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = AuthPersistenceContextTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "runtime.external-gate.secret-store-encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                "spring.datasource.url=jdbc:h2:mem:core_auth_persistence;MODE=PostgreSQL",
                "spring.datasource.username=sa",
                "spring.jpa.hibernate.ddl-auto=validate"
        })
class AuthPersistenceContextTest {
    @Autowired
    private ApplicationContext context;

    @Test
    void coreRegistersAuthAdapters() {
        assertThat(context.getBeansOfType(ApiKeyRepository.class)).containsOnlyKeys("apiKeyRepository");
        assertThat(context.getBeansOfType(AuthBootstrapStateRepository.class)).containsOnlyKeys("authBootstrapStateRepository");
        assertThat(context.getBeansOfType(AuthSessionRepository.class)).containsOnlyKeys("authSessionRepository");
        assertThat(context.getBeansOfType(IdentityLinkRepository.class)).containsOnlyKeys("identityLinkRepository");
        assertThat(context.getBeansOfType(UserRepository.class)).containsOnlyKeys("userRepository");
    }

    @Test
    void coreMigratesAndLocksPendingBootstrapState() {
        var repository = context.getBean(AuthBootstrapStateRepository.class);
        var state = repository.lockSingleton().orElseThrow();

        assertThat(state.getStatus()).isEqualTo(AuthBootstrapStatus.PENDING);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import(RuntimePersistenceConfiguration.class)
    static class TestApplication {
    }
}
