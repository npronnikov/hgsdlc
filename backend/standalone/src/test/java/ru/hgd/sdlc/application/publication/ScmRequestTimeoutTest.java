package ru.hgd.sdlc.application.publication;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.ScmApiClient;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.testsupport.ScmProviderTestProperties;

import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ScmRequestTimeoutTest {

    @ParameterizedTest
    @MethodSource("providers")
    void creationUsesGlobalTimeout(Function<ScmProviderProperties, ScmApiClient> factory) throws Exception {
        ScmApiClient client = factory.apply(properties("1750ms"));
        HttpClient http = httpClientResponding(201);
        try (MockedStatic<HttpClient> clients = mockStatic(HttpClient.class)) {
            clients.when(HttpClient::newHttpClient).thenReturn(http);
            createPullRequest(client);
            assertRequestTimeouts(http, 1, Duration.ofMillis(1750));
        }
    }

    @ParameterizedTest
    @MethodSource("providers")
    void transportFailureWithoutAMessageIsNamedByItsKind(Function<ScmProviderProperties, ScmApiClient> factory)
            throws Exception {
        ScmApiClient client = factory.apply(ScmProviderTestProperties.create());
        HttpClient http = org.mockito.Mockito.mock(HttpClient.class);
        // отказ соединения у JDK приходит без сообщения — в журнале оставался текст «PR creation failed: null»
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class)))
                .thenThrow(new java.net.ConnectException());
        try (MockedStatic<HttpClient> clients = mockStatic(HttpClient.class)) {
            clients.when(HttpClient::newHttpClient).thenReturn(http);

            ValidationException failure = assertThrows(ValidationException.class, () -> createPullRequest(client));

            assertEquals("PR creation failed: connection to the SCM API refused or host unreachable", failure.getMessage());
        }
    }

    @ParameterizedTest
    @MethodSource("providers")
    void stateFetchUsesGlobalTimeout(Function<ScmProviderProperties, ScmApiClient> factory) throws Exception {
        ScmApiClient client = factory.apply(properties("1750ms"));
        HttpClient http = httpClientResponding(404);
        try (MockedStatic<HttpClient> clients = mockStatic(HttpClient.class)) {
            clients.when(HttpClient::newHttpClient).thenReturn(http);
            client.fetchPrState(new PrCoordinates("owner", "repo", 1), "token", client.provider(),
                    "https://scm.example.com", "bot");
            assertRequestTimeouts(http, 1, Duration.ofMillis(1750));
        }
    }

    @ParameterizedTest
    @MethodSource("providersWithExistingPrLookup")
    void existingPrLookupUsesGlobalTimeout(Function<ScmProviderProperties, ScmApiClient> factory) throws Exception {
        ScmApiClient client = factory.apply(properties("1750ms"));
        HttpClient http = httpClientResponding(409);
        try (MockedStatic<HttpClient> clients = mockStatic(HttpClient.class)) {
            clients.when(HttpClient::newHttpClient).thenReturn(http);
            assertThrows(ValidationException.class, () -> createPullRequest(client));
            assertRequestTimeouts(http, 2, Duration.ofMillis(1750));
        }
    }

    @ParameterizedTest
    @MethodSource("providers")
    void missingSettingKeepsThirtySecondTimeout(Function<ScmProviderProperties, ScmApiClient> factory) throws Exception {
        ScmApiClient client = factory.apply(ScmProviderTestProperties.create());
        HttpClient http = httpClientResponding(201);
        try (MockedStatic<HttpClient> clients = mockStatic(HttpClient.class)) {
            clients.when(HttpClient::newHttpClient).thenReturn(http);
            createPullRequest(client);
            assertRequestTimeouts(http, 1, Duration.ofSeconds(30));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"0s", "-1s", "invalid"})
    void invalidTimeoutIsRejectedDuringBinding(String timeout) {
        assertThrows(BindException.class, () -> properties(timeout));
    }

    private static ScmProviderProperties properties(String timeout) {
        ScmProviderProperties properties = ScmProviderTestProperties.create();
        new Binder(new MapConfigurationPropertySource(Map.of("scm.request-timeout", timeout)))
                .bind("scm", Bindable.ofInstance(properties));
        return properties;
    }

    private static Stream<Function<ScmProviderProperties, ScmApiClient>> providers() {
        return Stream.concat(providersWithExistingPrLookup(), Stream.of(SourceControlScmApiClient::new));
    }

    private static Stream<Function<ScmProviderProperties, ScmApiClient>> providersWithExistingPrLookup() {
        return Stream.of(GithubScmApiClient::new, GitVerseScmApiClient::new,
                BitbucketScmApiClient::new, BitbucketCloudScmApiClient::new, GitlabScmApiClient::new);
    }

    private static void createPullRequest(ScmApiClient client) {
        client.createOrFindPullRequest("https://scm.example.com/owner/repo.git", "main", client.provider(),
                "https://scm.example.com", "token", "bot", "feature", "Title", "Description");
    }

    @SuppressWarnings("unchecked")
    private static HttpClient httpClientResponding(int status) throws Exception {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn("{}");
        when(response.headers()).thenReturn(HttpHeaders.of(Map.of(), (name, value) -> true));
        HttpClient http = mock(HttpClient.class);
        when(http.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(response);
        return http;
    }

    @SuppressWarnings("unchecked")
    private static void assertRequestTimeouts(HttpClient http, int count, Duration expected) throws Exception {
        ArgumentCaptor<HttpRequest> requests = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http, times(count)).send(requests.capture(), any(HttpResponse.BodyHandler.class));
        for (HttpRequest request : requests.getAllValues()) {
            assertEquals(expected, request.timeout().orElse(null), request.method() + " " + request.uri());
        }
    }
}
