package ru.hgd.sdlc.application.publication;

import java.io.IOException;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;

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

@Component
public class ScmApiClientRouter implements ScmProviderRegistry, ScmPrService {

    private final List<ScmApiClient> orderedClients;
    private final Map<String, ScmApiClient> clientsByProvider;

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
                defaultProvider(),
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
                    return new PrCoordinates(
                            apiMatcher.group(1),
                            apiMatcher.group(2),
                            Integer.parseInt(apiMatcher.group(3))
                    );
                }
                Matcher uiMatcher = client.pullRequestPathPattern().matcher(path);
                if (uiMatcher.matches()) {
                    return new PrCoordinates(
                            uiMatcher.group(1),
                            uiMatcher.group(2),
                            Integer.parseInt(uiMatcher.group(3))
                    );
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
        return clientFor(scmProvider).createOrFindPullRequest(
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
        String normalized = normalizeScmProviderValue(provider);
        ScmApiClient client = clientsByProvider.get(normalized);
        if (client == null) {
            throw new ValidationException("Unsupported scm_provider: " + normalized);
        }
        return client;
    }

    private String normalizeScmProviderValue(String provider) {
        return provider == null ? "" : provider.trim().toLowerCase(java.util.Locale.ROOT);
    }
}
