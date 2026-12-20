package ru.hgd.sdlc.application.project;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.project.port.out.ProjectScmRepositoryValidation;
import ru.hgd.sdlc.application.settings.ScmProviderConfigReader;
import ru.hgd.sdlc.domain.project.ProjectRepositoryEntity;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class ProjectScmProviderValidator implements ProjectScmRepositoryValidation {
    private static final Pattern SCP_LIKE_REMOTE = Pattern.compile("^(?:[^@\\s]+@)?([^:/\\s]+):.+$");

    private final ScmProviderConfigReader providerConfigs;

    public ProjectScmProviderValidator(ScmProviderConfigReader providerConfigs) {
        this.providerConfigs = providerConfigs;
    }

    @Override
    public void validate(UUID scmProviderId, List<ProjectRepositoryEntity> repositories) {
        if (scmProviderId == null || repositories == null || repositories.isEmpty()) {
            return;
        }
        ScmProviderConfig provider = providerConfigs.getRequiredMetadata(scmProviderId);
        Set<String> allowedHosts = providerRepositoryHosts(provider);
        String providerName = provider.getName() == null ? "selected provider" : provider.getName();
        if (allowedHosts.isEmpty()) {
            throw new ValidationException("Selected SCM provider \"" + providerName
                    + "\" must have API base URL to validate repository host.");
        }
        for (ProjectRepositoryEntity repository : repositories) {
            if (repository == null) {
                continue;
            }
            String repoUrl = trimToNull(repository.getRepoUrl());
            if (repoUrl == null) {
                continue;
            }
            String repositoryHost = repositoryRemoteHost(repoUrl);
            String alias = repository.getAlias() == null ? "" : repository.getAlias();
            if (repositoryHost == null) {
                throw new ValidationException("repository \"" + alias + "\" URL must include a host");
            }
            if (!allowedHosts.contains(repositoryHost)) {
                throw new ValidationException("repository \"" + alias + "\" host " + repositoryHost
                        + " does not match SCM provider \"" + providerName + "\" hosts: "
                        + String.join(", ", allowedHosts));
            }
        }
    }

    private Set<String> providerRepositoryHosts(ScmProviderConfig provider) {
        String apiHost = urlHost(provider == null ? null : provider.getApiBaseUrl());
        Set<String> hosts = new LinkedHashSet<>();
        if (apiHost == null) {
            return hosts;
        }
        hosts.add(apiHost);
        if (apiHost.startsWith("api.")) {
            hosts.add(apiHost.substring(4));
        }
        return hosts;
    }

    private String repositoryRemoteHost(String repoUrl) {
        String urlHost = urlHost(repoUrl);
        if (urlHost != null) {
            return urlHost;
        }
        Matcher matcher = SCP_LIKE_REMOTE.matcher(repoUrl);
        if (matcher.matches()) {
            return normalizeHost(matcher.group(1));
        }
        return null;
    }

    private String urlHost(String value) {
        String normalized = trimToNull(value);
        if (normalized == null) {
            return null;
        }
        try {
            URI uri = new URI(normalized);
            return normalizeHost(uri.getHost());
        } catch (URISyntaxException ex) {
            return null;
        }
    }

    private String normalizeHost(String host) {
        String normalized = trimToNull(host);
        if (normalized == null) {
            return null;
        }
        normalized = normalized.toLowerCase(Locale.ROOT);
        if (normalized.endsWith(".")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
