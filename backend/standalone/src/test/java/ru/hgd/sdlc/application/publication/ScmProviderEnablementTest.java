package ru.hgd.sdlc.application.publication;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.ScmApiClient;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.application.settings.port.out.ScmProviderConfigRepository;
import ru.hgd.sdlc.application.shared.secret.SecretStorePort;
import ru.hgd.sdlc.bootstrap.ScmReadConfiguration;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

class ScmProviderEnablementTest {
    private static final List<String> PROVIDERS = List.of("github", "gitea", "bitbucket", "bitbucket-cloud", "source-control", "gitlab");

    @Test
    void packagedApplicationConfigEnablesTheDefaultProviders() {
        configDataRunner().run(context -> {
            assertThat(context).hasNotFailed();
            ScmProviderRegistry registry = context.getBean(ScmProviderRegistry.class);
            assertThat(registry.availableProviders()).extracting("value")
                    .containsExactlyInAnyOrder("github", "gitlab", "gitea", "bitbucket", "bitbucket-cloud");
            assertThat(registry.defaultProvider()).isEqualTo("github");
        });
    }

    @Test
    void replacingApplicationConfigEnablesOnlyTheExplicitProviders(@TempDir Path tempDir) throws IOException {
        var config = Files.writeString(tempDir.resolve("scm.properties"), """
                scm.providers.gitlab.enabled=true
                scm.providers.gitlab.ui-pr-path=.*
                scm.providers.gitlab.api-pr-path=.*
                """);
        configDataRunner().withPropertyValues("spring.config.location=" + config.toUri()).run(context -> {
            assertThat(context).hasNotFailed();
            ScmProviderRegistry registry = context.getBean(ScmProviderRegistry.class);
            assertThat(registry.availableProviders()).extracting("value").containsExactly("gitlab");
            assertThat(registry.defaultProvider()).isEqualTo("gitlab");
        });
    }

    private ApplicationContextRunner configDataRunner() {
        return new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withUserConfiguration(ScmReadConfiguration.class, PropertyBinding.class)
                .withBean(ScmProviderConfigRepository.class, () -> mock(ScmProviderConfigRepository.class))
                .withBean(SecretStorePort.class, () -> mock(SecretStorePort.class));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties
    static class PropertyBinding {
    }

    @ParameterizedTest
    @ValueSource(strings = {"github", "gitea", "bitbucket", "bitbucket-cloud", "source-control", "gitlab"})
    void onlyExplicitlyEnabledTypeIsAvailable(String provider) {
        runner().withPropertyValues("scm.providers." + provider + ".enabled=true").run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(ScmApiClient.class);
            ScmProviderRegistry registry = context.getBean(ScmProviderRegistry.class);
            assertThat(registry.availableProviders()).extracting("value").containsExactly(provider);
            assertThat(registry.defaultProvider()).isEqualTo(provider);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"github", "gitea", "bitbucket", "bitbucket-cloud", "source-control", "gitlab"})
    void explicitlyDisabledTypeCannotBeUsed(String provider) {
        runner().withPropertyValues("scm.providers." + provider + ".enabled=false").run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(ScmApiClient.class);
            ScmApiClientRouter router = context.getBean(ScmApiClientRouter.class);
            assertThat(router.availableProviders()).isEmpty();
            assertThrows(ValidationException.class, () -> router.createOrFindPullRequest(
                    ScmPrService.CallScope.UNSCOPED,
                    "https://example.com/org/repo.git", "main", provider, "https://example.com",
                    "token", "bot", "feature", "Title", "Body"));
            assertThrows(ValidationException.class, () -> router.fetchPrState(
                    new PrCoordinates("org", "repo", 1), "token", provider, "https://example.com", "bot"));
        });
    }

    @Test
    void missingFlagsDisableAllTypesWithoutBreakingRegistryStartup() {
        runner().run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(ScmApiClient.class);
            assertThat(context.getBean(ScmProviderRegistry.class).availableProviders()).isEmpty();
        });
    }

    @Test
    void disabledTypeDoesNotRequireItsConfiguration() {
        new ApplicationContextRunner().withUserConfiguration(Clients.class).run(context ->
                assertThat(context).hasNotFailed().doesNotHaveBean(ScmApiClient.class));
    }

    @Test
    void enabledTypesRemainUsableWhenGithubDefaultIsDisabled() {
        runner().withPropertyValues("scm.providers.github.default-provider=true",
                "scm.providers.github.enabled=false", "scm.providers.bitbucket.enabled=true").run(context -> {
            ScmProviderRegistry registry = context.getBean(ScmProviderRegistry.class);
            assertThat(registry.normalizeScmProvider("bitbucket")).isEqualTo("bitbucket");
            assertThat(registry.defaultProvider()).isEqualTo("bitbucket");
            assertThrows(ValidationException.class, () -> registry.normalizeScmProvider("github"));
        });
    }

    private ApplicationContextRunner runner() {
        List<String> properties = new ArrayList<>();
        for (String provider : PROVIDERS) {
            properties.add("scm.providers." + provider + ".ui-pr-path=.*");
            properties.add("scm.providers." + provider + ".api-pr-path=.*");
        }
        return new ApplicationContextRunner().withUserConfiguration(Clients.class)
                .withPropertyValues(properties.toArray(String[]::new));
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(ScmProviderProperties.class)
    @Import({GithubScmApiClient.class, GitVerseScmApiClient.class, BitbucketScmApiClient.class,
            BitbucketCloudScmApiClient.class, SourceControlScmApiClient.class, GitlabScmApiClient.class, ScmApiClientRouter.class})
    static class Clients {
    }
}
