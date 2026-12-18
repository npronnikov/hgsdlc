package ru.hgd.sdlc.application.publication;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.ScmApiClient;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderOption;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;
import ru.hgd.sdlc.testsupport.ScmProviderTestProperties;

import static org.mockito.ArgumentMatchers.any;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

class ScmApiClientRoutingTest {

    @ParameterizedTest
    @CsvSource({
            "github, /team/catalog/pull/42, team",
            "github, /repos/team/catalog/pulls/42, team",
            "gitea, /team/catalog/pulls/42, team",
            "gitea, /api/v1/repos/team/catalog/pulls/42, team",
            "bitbucket, /projects/team/repos/catalog/pull-requests/42, team",
            "bitbucket, /rest/api/1.0/projects/team/repos/catalog/pull-requests/42, team",
            "bitbucket, /users/john/repos/catalog/pull-requests/42, ~john",
            "bitbucket-cloud, /team/catalog/pull-requests/42, team",
            "bitbucket-cloud, /repositories/team/catalog/pullrequests/42, team",
            "source-control, /sc/team/catalog/pulls/42, team",
            "source-control, /sc/api/v3/repos/tenant/team/catalog/pulls/42, team"
    })
    void parsingPreservesExistingProviders(String provider, String path, String owner) {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(TestConfig.class)) {
            ScmPrService service = context.getBean(ScmPrService.class);
            Assertions.assertEquals(new PrCoordinates(owner, "catalog", 42), service.parsePrUrl(
                    "https://scm.example.com" + path));
        }
    }

    @Test
    void springChoosesProviderSpecificClientByProviderName() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(TestConfig.class)) {
            ScmProviderRegistry router = context.getBean(ScmProviderRegistry.class);
            ScmPrService prService = context.getBean(ScmPrService.class);
            Map<String, ScmApiClient> clients = context.getBeansOfType(ScmApiClient.class).values().stream()
                    .collect(Collectors.toMap(ScmApiClient::provider, client -> client));

            Assertions.assertInstanceOf(GithubScmApiClient.class, clients.get("github"));
            Assertions.assertInstanceOf(GitlabScmApiClient.class, clients.get("gitlab"));
            Assertions.assertInstanceOf(GitVerseScmApiClient.class, clients.get("gitea"));
            Assertions.assertInstanceOf(BitbucketScmApiClient.class, clients.get("bitbucket"));
            Assertions.assertInstanceOf(BitbucketCloudScmApiClient.class, clients.get("bitbucket-cloud"));
            Assertions.assertInstanceOf(SourceControlScmApiClient.class, clients.get("source-control"));
            Assertions.assertNotNull(clients.get("bitbucket-cloud"));
            Assertions.assertEquals("https://api.gitverse.ru", clients.get("gitea").defaultApiBaseUrl());
            Assertions.assertEquals(
                    java.util.List.of("github", "gitlab", "gitea", "bitbucket", "bitbucket-cloud", "source-control"),
                    router.availableProviders().stream().map(ScmProviderOption::value).toList()
            );
            Assertions.assertEquals("github", router.defaultProvider());
            Assertions.assertEquals("gitlab", router.normalizeScmProvider("GitLab"));
            Assertions.assertEquals("https://gitlab.com", router.normalizeScmApiBaseUrl("gitlab", ""));
            Assertions.assertEquals("https://gitlab.example.com",
                    router.normalizeScmApiBaseUrl("gitlab", "https://gitlab.example.com/"));
            Assertions.assertEquals(new PrCoordinates("group/sub", "catalog", 42),
                    prService.parsePrUrl("https://gitlab.example.com/group/sub/catalog/-/merge_requests/42"));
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
                    new PrCoordinates("test-owner", "test-repo", 107),
                    prService.parsePrUrl("https://scm.example.com/sc/api/v3/repos/test-tenant/test-owner/test-repo/pulls/107")
            );
            Assertions.assertEquals(
                    new PrCoordinates("other-owner", "other-repo", 2),
                    prService.parsePrUrl("https://scm.example.com/sc/other-owner/other-repo/pulls/2")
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
        GitlabScmApiClient gitlabScmApiClient(ScmProviderProperties scmProviderProperties) {
            return new GitlabScmApiClient(scmProviderProperties);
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

    @Test
    void pullRequestCallIsJournaledWithTheStatusCodeOfTheRepositoryAnswer() {
        ScmApiClient client = org.mockito.Mockito.mock(ScmApiClient.class);
        org.mockito.Mockito.when(client.provider()).thenReturn("github");
        ScmApiClientRouter router = new ScmApiClientRouter(List.of(client));
        ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder integrationCalls =
                org.mockito.Mockito.mock(ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder.class);
        org.springframework.test.util.ReflectionTestUtils.setField(router, "integrationCalls", integrationCalls);
        org.mockito.Mockito.doThrow(new ru.hgd.sdlc.domain.shared.ValidationException(
                        "PR creation failed: HTTP 502 upstream unavailable"))
                .when(client).createOrFindPullRequest(any(), any(), any(), any(), any(), any(), any(), any(), any());

        Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ValidationException.class, () -> router
                .createOrFindPullRequest(ScmPrService.CallScope.UNSCOPED, "https://github.com/team/catalog.git", "main",
                        "github", null, null, "bot", "feature/x", "t", "b"));

        org.mockito.Mockito.verify(integrationCalls).call("scm", "github", null, null, false, "http_502",
                "PR creation failed: HTTP 502 upstream unavailable", java.util.Map.of("provider_type", "github"));
    }

    @Test
    void pullRequestCallIsJournaledWithTheProvidersNameAndItsType() {
        ScmApiClient client = org.mockito.Mockito.mock(ScmApiClient.class);
        org.mockito.Mockito.when(client.provider()).thenReturn("github");
        ScmApiClientRouter router = new ScmApiClientRouter(List.of(client));
        ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder integrationCalls =
                org.mockito.Mockito.mock(ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder.class);
        org.springframework.test.util.ReflectionTestUtils.setField(router, "integrationCalls", integrationCalls);
        java.util.UUID runId = java.util.UUID.randomUUID();
        java.util.UUID projectId = java.util.UUID.randomUUID();

        router.createOrFindPullRequest(new ScmPrService.CallScope(runId, projectId, "  GitHub Enterprise  "),
                "https://github.com/team/catalog.git", "main", "github", null, "t", "bot", "feature/x", "t", "b");

        // несколько провайдеров одного типа различаются только именем из настроек; тип остаётся в деталях
        org.mockito.Mockito.verify(integrationCalls).call("scm", "GitHub Enterprise", runId, projectId, true, "ok",
                null, java.util.Map.of("provider_type", "github"));
    }

    @Test
    void pullRequestCallRejectedBeforeItIsSentStaysARejection() {
        ScmApiClientRouter router = new ScmApiClientRouter(List.of(
                contextBean()));
        ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder integrationCalls =
                org.mockito.Mockito.mock(ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder.class);
        org.springframework.test.util.ReflectionTestUtils.setField(router, "integrationCalls", integrationCalls);

        Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ValidationException.class, () -> router
                .createOrFindPullRequest(ScmPrService.CallScope.UNSCOPED, "https://github.com/team/catalog.git", "main",
                        "github", null, "", "bot", "feature/x", "t", "b"));

        org.mockito.Mockito.verify(integrationCalls).call("scm", "github", null, null, false, "rejected",
                "scm_api_token is required for PR mode", java.util.Map.of("provider_type", "github"));
    }

    @Test
    void pullRequestCallThatFailedInTransportIsAJournalTransportErrorOfTheRun() {
        ScmApiClient client = org.mockito.Mockito.mock(ScmApiClient.class);
        org.mockito.Mockito.when(client.provider()).thenReturn("github");
        ScmApiClientRouter router = new ScmApiClientRouter(List.of(client));
        ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder integrationCalls =
                org.mockito.Mockito.mock(ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder.class);
        org.springframework.test.util.ReflectionTestUtils.setField(router, "integrationCalls", integrationCalls);
        java.util.UUID runId = java.util.UUID.randomUUID();
        java.util.UUID projectId = java.util.UUID.randomUUID();
        org.mockito.Mockito.doThrow(new ru.hgd.sdlc.domain.shared.ValidationException(
                        "PR creation failed: connection to the SCM API refused or host unreachable"))
                .when(client).createOrFindPullRequest(any(), any(), any(), any(), any(), any(), any(), any(), any());

        Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ValidationException.class, () -> router
                .createOrFindPullRequest(new ScmPrService.CallScope(runId, projectId),
                        "https://github.com/team/catalog.git", "main", "github", null, null, "bot", "feature/x", "t", "b"));

        org.mockito.Mockito.verify(integrationCalls).call("scm", "github", runId, projectId, false, "transport_error",
                "PR creation failed: connection to the SCM API refused or host unreachable",
                java.util.Map.of("provider_type", "github"));
    }

    @Test
    void failureWithoutAMessageIsNamedByItsKind() {
        ScmApiClient client = org.mockito.Mockito.mock(ScmApiClient.class);
        org.mockito.Mockito.when(client.provider()).thenReturn("github");
        ScmApiClientRouter router = new ScmApiClientRouter(List.of(client));
        ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder integrationCalls =
                org.mockito.Mockito.mock(ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder.class);
        org.springframework.test.util.ReflectionTestUtils.setField(router, "integrationCalls", integrationCalls);
        org.mockito.Mockito.doThrow(new IllegalStateException())
                .when(client).createOrFindPullRequest(any(), any(), any(), any(), any(), any(), any(), any(), any());

        Assertions.assertThrows(IllegalStateException.class, () -> router.createOrFindPullRequest(
                ScmPrService.CallScope.UNSCOPED, "https://github.com/team/catalog.git", "main",
                "github", null, null, "bot", "feature/x", "t", "b"));

        org.mockito.Mockito.verify(integrationCalls).call("scm", "github", null, null, false, "transport_error",
                "IllegalStateException", java.util.Map.of("provider_type", "github"));
    }

    private static GithubScmApiClient contextBean() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(TestConfig.class)) {
            return context.getBean(GithubScmApiClient.class);
        }
    }
}
