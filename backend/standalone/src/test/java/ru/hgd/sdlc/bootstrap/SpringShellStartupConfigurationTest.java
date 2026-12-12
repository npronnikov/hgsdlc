package ru.hgd.sdlc.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.shell.ShellRunner;
import org.springframework.shell.boot.ShellRunnerAutoConfiguration;

import java.io.IOException;

class SpringShellStartupConfigurationTest {
    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ShellRunnerAutoConfiguration.class))
            .withInitializer(SpringShellStartupConfigurationTest::loadApplicationYaml);

    @Test
    void applicationConfigurationDisablesShellRunners() {
        contextRunner.run(context ->
                org.assertj.core.api.Assertions.assertThat(context)
                        .doesNotHaveBean(ShellRunner.class)
        );
    }

    private static void loadApplicationYaml(ConfigurableApplicationContext context) {
        YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
        try {
            loader.load("applicationConfig", new ClassPathResource("application.yml"))
                    .forEach(context.getEnvironment().getPropertySources()::addLast);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to load application.yml", ex);
        }
    }
}
