package ru.hgd.sdlc.application.auth.initialize;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import ru.hgd.sdlc.application.auth.AuthBootstrapProperties;
import ru.hgd.sdlc.application.auth.AuthProperties;
import ru.hgd.sdlc.application.auth.UserAccountPolicy;
import ru.hgd.sdlc.application.auth.port.out.UserRepository;
import ru.hgd.sdlc.application.team.port.out.TeamRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class AuthInitializerConditionTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(UserRepository.class, () -> mock(UserRepository.class))
            .withBean(PasswordEncoder.class, () -> mock(PasswordEncoder.class))
            .withBean(AuthProperties.class, AuthProperties::new)
            .withBean(TeamRepository.class, () -> mock(TeamRepository.class))
            .withBean(InitialAdminBootstrapService.class, () -> mock(InitialAdminBootstrapService.class))
            .withBean(AuthBootstrapProperties.class, AuthBootstrapProperties::new)
            .withBean(PasswordSecretReader.class, PasswordSecretReader::new)
            .withBean(UserAccountPolicy.class, UserAccountPolicy::new)
            .withUserConfiguration(SeedUserInitializer.class, InitialAdminBootstrap.class);

    @Test
    void seedModeCreatesOnlySeedInitializer() {
        runner.withPropertyValues("auth.initialization.mode=seed").run(context -> {
            assertThat(context).hasSingleBean(SeedUserInitializer.class);
            assertThat(context).doesNotHaveBean(InitialAdminBootstrap.class);
        });
    }

    @Test
    void bootstrapModeCreatesOnlyBootstrapInitializer() {
        runner.withPropertyValues("auth.initialization.mode=bootstrap").run(context -> {
            assertThat(context).doesNotHaveBean(SeedUserInitializer.class);
            assertThat(context).hasSingleBean(InitialAdminBootstrap.class);
        });
    }

    @Test
    void noneModeCreatesNoInitializer() {
        runner.withPropertyValues("auth.initialization.mode=none").run(context -> {
            assertThat(context).doesNotHaveBean(SeedUserInitializer.class);
            assertThat(context).doesNotHaveBean(InitialAdminBootstrap.class);
        });
    }
}
