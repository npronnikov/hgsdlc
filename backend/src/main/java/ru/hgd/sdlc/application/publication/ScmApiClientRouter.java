package ru.hgd.sdlc.application.publication;

import java.io.IOException;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import ru.hgd.sdlc.application.publication.port.out.PrCoordinates;
import ru.hgd.sdlc.application.publication.port.out.PrResult;
import ru.hgd.sdlc.application.publication.port.out.PrState;
import ru.hgd.sdlc.application.publication.port.out.ScmApiClient;
import ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderOption;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder;

@Component
public class ScmApiClientRouter implements ScmProviderRegistry, ScmPrService {

    private final List<ScmApiClient> orderedClients;
    private final Map<String, ScmApiClient> clientsByProvider;

    /** Журнал действий: необязательная зависимость — роутер собирается вручную в тестах. */
    @Autowired(required = false)
    private IntegrationCallRecorder integrationCalls;

    public ScmApiClientRouter(List<ScmApiClient> clients) {
        this.orderedClients = List.copyOf(clients);
        Map<String, ScmApiClient> byProvider = new LinkedHashMap<>();
        for (ScmApiClient client : orderedClients) {
            ScmApiClient existing = byProvider.put(client.provider(), client);
            if (existing != null) {
                throw new ValidationException("Duplicate SCM client bean for provider: " + client.provider());
            }
        }
        this.clientsByProvider = Map.copyOf(byProvider);
    }

    @Override
    public String normalizeScmProvider(String rawProvider) {
        return ScmApiClientHelper.normalizeScmProvider(
                rawProvider,
                rawProvider == null || rawProvider.isBlank() ? defaultProvider() : "",
                orderedClients.stream().map(ScmApiClient::provider).toList()
        );
    }

    @Override
    public String normalizeScmApiBaseUrl(String provider, String rawBaseUrl) {
        String normalizedProvider = normalizeScmProvider(provider);
        String defaultApiBaseUrl = clientFor(normalizeScmProvider(provider)).defaultApiBaseUrl();
        return ScmApiClientHelper.normalizeScmApiBaseUrl(normalizedProvider, rawBaseUrl, defaultApiBaseUrl);
    }

    @Override
    public PrCoordinates parsePrUrl(String prUrl) {
        try {
            URI uri = URI.create(prUrl.trim());
            String path = uri.getPath() == null ? "" : uri.getPath().trim();
            for (ScmApiClient client : orderedClients) {
                Matcher apiMatcher = client.apiPullRequestPathPattern().matcher(path);
                if (apiMatcher.matches()) {
                    return client.pullRequestCoordinates(apiMatcher, path);
                }
                Matcher uiMatcher = client.pullRequestPathPattern().matcher(path);
                if (uiMatcher.matches()) {
                    return client.pullRequestCoordinates(uiMatcher, path);
                }
            }
            return null;
        } catch (Exception ex) {
            return null;
        }
    }

    @Override
    public PrResult createOrFindPullRequest(
            String repoUrl,
            String defaultBranch,
            String scmProvider,
            String scmApiBaseUrl,
            String scmApiToken,
            String gitUsername,
            String branchName,
            String title,
            String body
    ) {
        try {
            PrResult result = clientFor(scmProvider).createOrFindPullRequest(
                    repoUrl,
                    defaultBranch,
                    scmProvider,
                    scmApiBaseUrl,
                    scmApiToken,
                    gitUsername,
                    branchName,
                    title,
                    body
            );
            recordCall(scmProvider, true, "ok", null);
            return result;
        } catch (RuntimeException ex) {
            recordCall(scmProvider, false, statusOf(ex), ex.getMessage());
            throw ex;
        }
    }

    private static final Pattern HTTP_STATUS = Pattern.compile("HTTP (\\d{3})");

    /**
     * Клиенты заворачивают и отказ хранилища, и сбой транспорта в ValidationException; код состояния
     * ответа остаётся только в тексте {@code HTTP 502}. Иначе — отклонение на нашей стороне.
     */
    private static String statusOf(RuntimeException ex) {
        if (!(ex instanceof ValidationException)) {
            return "transport_error";
        }
        Matcher http = HTTP_STATUS.matcher(String.valueOf(ex.getMessage()));
        return http.find() ? "http_" + http.group(1) : "rejected";
    }

    /** Создание merge request в хранилище исходников — событие журнала без адреса и токена. */
    private void recordCall(String provider, boolean success, String status, String message) {
        if (integrationCalls != null) {
            integrationCalls.call("scm", normalizeScmProvider(provider), null, null, success, status, message);
        }
    }

    @Override
    public PrState fetchPrState(
            PrCoordinates pr,
            String token,
            String provider,
            String apiBaseUrl,
            String gitUsername
    ) throws IOException, InterruptedException {
        return clientFor(provider).fetchPrState(pr, token, provider, apiBaseUrl, gitUsername);
    }

    @Override
    public List<ScmProviderOption> availableProviders() {
        return orderedClients.stream()
                .map(client -> new ScmProviderOption(
                        client.provider(),
                        client.displayName(),
                        client.isDefaultProvider(),
                        client.defaultApiBaseUrl()
                ))
                .toList();
    }

    @Override
    public String defaultProvider() {
        for (ScmApiClient client : orderedClients) {
            if (client.isDefaultProvider()) {
                return client.provider();
            }
        }
        if (orderedClients.isEmpty()) {
            throw new ValidationException("No SCM clients are configured");
        }
        return orderedClients.get(0).provider();
    }

    private ScmApiClient clientFor(String provider) {
        String normalized = normalizeScmProvider(provider);
        ScmApiClient client = clientsByProvider.get(normalized);
        if (client == null) {
            throw new ValidationException("Unsupported scm_provider: " + normalized);
        }
        return client;
    }
}
