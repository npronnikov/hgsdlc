package ru.hgd.sdlc.application.publication;

import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.PR_CREATION_FAILED;
import static ru.hgd.sdlc.application.publication.port.out.ScmApiClientHelper.transportFailure;

import java.io.IOException;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
import ru.hgd.sdlc.application.publication.port.out.ScmPrService.CallScope;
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
            CallScope scope,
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
            recordCall(scope, scmProvider, true, "ok", null);
            return result;
        } catch (RuntimeException ex) {
            recordCall(scope, scmProvider, false, statusOf(ex), transportFailure(ex));
            throw ex;
        }
    }

    private static final Pattern HTTP_STATUS = Pattern.compile("HTTP (\\d{3})");

    /**
     * Клиенты заворачивают и отказ хранилища, и сбой транспорта в ValidationException; код состояния
     * ответа остаётся только в тексте {@code HTTP 502}. Текст создания merge request без кода состояния
     * ответа — сбой транспорта. Иначе — отклонение на нашей стороне.
     */
    private static String statusOf(RuntimeException ex) {
        if (!(ex instanceof ValidationException)) {
            return "transport_error";
        }
        String message = String.valueOf(ex.getMessage());
        Matcher http = HTTP_STATUS.matcher(message);
        if (http.find()) {
            return "http_" + http.group(1);
        }
        return message.startsWith(PR_CREATION_FAILED) ? "transport_error" : "rejected";
    }

    /** Создание merge request в хранилище исходников — событие журнала без адреса и токена. */
    private void recordCall(CallScope scope, String provider, boolean success, String status, String message) {
        if (integrationCalls != null) {
            CallScope call = scope == null ? CallScope.UNSCOPED : scope;
            String type = normalizeScmProvider(provider);
            // адресат — имя провайдера в настройках: провайдеры одного типа различаются только им
            String destination = call.destination() == null || call.destination().isBlank()
                    ? type : call.destination().strip();
            integrationCalls.call("scm", destination, call.runId(), call.projectId(), success,
                    status, message, Map.of("provider_type", type));
        }
    }

    @Override
    public Optional<PrResult> findExistingPullRequest(String repoUrl, String targetBranch, String provider,
                                                     String apiBaseUrl, String token, String gitUsername,
                                                     String sourceBranch) throws InterruptedException {
        return clientFor(provider).findExistingPullRequest(repoUrl, targetBranch, provider, apiBaseUrl, token,
                gitUsername, sourceBranch);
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
