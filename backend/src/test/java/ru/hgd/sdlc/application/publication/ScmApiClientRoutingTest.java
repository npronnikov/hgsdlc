package ru.hgd.sdlc.application.publication;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.ScmApiClient;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderOption;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;
import ru.hgd.sdlc.testsupport.ScmProviderTestProperties;

import java.util.Map;
import java.util.stream.Collectors;

class ScmApiClientRoutingTest {

    @Test
    void springChoosesProviderSpecificClientByProviderName() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(TestConfig.class)) {
            ScmProviderRegistry router = context.getBean(ScmProviderRegistry.class);
            ScmPrService prService = context.getBean(ScmPrService.class);
            Map<String, ScmApiClient> clients = context.getBeansOfType(ScmApiClient.class).values().stream()
                    .collect(Collectors.toMap(ScmApiClient::provider, client -> client));

            Assertions.assertInstanceOf(GithubScmApiClient.class, clients.get("github"));
            Assertions.assertInstanceOf(GitVerseScmApiClient.class, clients.get("gitea"));
            Assertions.assertInstanceOf(BitbucketScmApiClient.class, clients.get("bitbucket"));
            Assertions.assertInstanceOf(BitbucketCloudScmApiClient.class, clients.get("bitbucket-cloud"));
            Assertions.assertInstanceOf(SourceControlScmApiClient.class, clients.get("source-control"));
            Assertions.assertNotNull(clients.get("bitbucket-cloud"));
            Assertions.assertEquals("https://api.gitverse.ru", clients.get("gitea").defaultApiBaseUrl());
            Assertions.assertEquals(
                    java.util.List.of("github", "gitea", "bitbucket", "bitbucket-cloud", "source-control"),
                    router.availableProviders().stream().map(ScmProviderOption::value).toList()
            );
            Assertions.assertEquals("github", router.defaultProvider());
            Assertions.assertEquals("source-control", router.normalizeScmProvider("source control"));
            Assertions.assertEquals("source-control", router.normalizeScmProvider("source_control"));
            Assertions.assertEquals("source-control", router.normalizeScmProvider("source-control"));
            Assertions.assertEquals(
                    new PrCoordinates("PRJ", "catalog", 101),
                    prService.parsePrUrl("https://bitbucket.example.com/projects/PRJ/repos/catalog/pull-requests/101")
            );
            Assertions.assertEquals(
                    new PrCoordinates("PRJ", "catalog", 102),
                    prService.parsePrUrl("https://bitbucket.example.com/rest/api/1.0/projects/PRJ/repos/catalog/pull-requests/102")
            );
            Assertions.assertEquals(
                    new PrCoordinates("PRJ", "catalog", 103),
                    prService.parsePrUrl("https://github.example.com/PRJ/catalog/pull/103")
            );
            Assertions.assertEquals(
                    new PrCoordinates("PRJ", "catalog", 104),
                    prService.parsePrUrl("https://github.example.com/api/v1/repos/PRJ/catalog/pulls/104")
            );
            Assertions.assertEquals(
                    new PrCoordinates("PRJ", "catalog", 105),
                    prService.parsePrUrl("https://bitbucket.example.com/PRJ/catalog/pull-requests/105")
            );
            Assertions.assertEquals(
                    new PrCoordinates("~john", "catalog", 106),
                    prService.parsePrUrl("https://bitbucket.example.com/users/john/repos/catalog/pull-requests/106")
            );
            Assertions.assertEquals(
                    new PrCoordinates("DEVOPS", "mcp-sourcecontrol", 107),
                    prService.parsePrUrl("https://sc-ci.sber.ru/sc/api/v3/repos/167df516-b484-48d5-ac64-d8645d456db9/DEVOPS/mcp-sourcecontrol/pulls/107")
            );
            Assertions.assertEquals(
                    new PrCoordinates("UPF-SOURCE", "catalog", 2),
                    prService.parsePrUrl("https://sc-ci.sber.ru/sc/UPF-SOURCE/catalog/pulls/2")
            );
        }
    }

    @Configuration
    static class TestConfig {

        @Bean
        ScmProviderProperties scmProviderProperties() {
            return ScmProviderTestProperties.create();
        }

        @Bean
        GithubScmApiClient githubScmApiClient(ScmProviderProperties scmProviderProperties) {
            return new GithubScmApiClient(scmProviderProperties);
        }

        @Bean
        GitVerseScmApiClient gitVerseScmApiClient(ScmProviderProperties scmProviderProperties) {
            return new GitVerseScmApiClient(scmProviderProperties);
        }

        @Bean
        BitbucketScmApiClient bitbucketScmApiClient(ScmProviderProperties scmProviderProperties) {
            return new BitbucketScmApiClient(scmProviderProperties);
        }

        @Bean
        BitbucketCloudScmApiClient bitbucketCloudScmApiClient(ScmProviderProperties scmProviderProperties) {
            return new BitbucketCloudScmApiClient(scmProviderProperties);
        }

        @Bean
        SourceControlScmApiClient sourceControlScmApiClient(ScmProviderProperties scmProviderProperties) {
            return new SourceControlScmApiClient(scmProviderProperties);
        }

        @Bean
        ScmApiClientRouter scmApiClientRouter(java.util.List<ScmApiClient> clients) {
            return new ScmApiClientRouter(clients);
        }
    }
}
