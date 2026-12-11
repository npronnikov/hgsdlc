package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

@Component
public class ScmGitAuthService {

    public void validateGitCredentials(String repoUrl, ScmProviderConfig provider) {
        if (!isHttpRepoUrl(repoUrl)) {
            return;
        }
        String username = provider == null ? null : TextUtil.trimToNull(provider.getUsername());
        String token = provider == null ? null : TextUtil.trimToNull(provider.getApiToken());
        if (username == null || token == null) {
            throw new ValidationException("SCM username and API token are required for HTTPS repository URL");
        }
    }

    public List<String> applyHttpAuth(List<String> command, String repoUrl, ScmProviderConfig provider) {
        if (!isHttpRepoUrl(repoUrl)) {
            return command;
        }
        validateGitCredentials(repoUrl, provider);
        if (command == null || command.isEmpty() || !"git".equals(command.getFirst())) {
            throw new ValidationException("git command must start with git");
        }
        List<String> authenticated = new ArrayList<>();
        authenticated.add("git");
        authenticated.add("-c");
        authenticated.add("http.extraHeader=Authorization: Basic " + encodeBasicAuth(provider.getUsername(), provider.getApiToken()));
        authenticated.addAll(command.subList(1, command.size()));
        return List.copyOf(authenticated);
    }

    public boolean isHttpRepoUrl(String repoUrl) {
        String normalized = TextUtil.trimToNull(repoUrl);
        if (normalized == null) {
            return false;
        }
        try {
            URI uri = URI.create(normalized);
            String scheme = uri.getScheme();
            return "https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private String encodeBasicAuth(String username, String token) {
        String value = username + ":" + token;
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }
}
