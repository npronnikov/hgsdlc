package ru.hgd.sdlc.application.settings;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.List;
import java.util.UUID;

class ScmGitAuthServiceTest {

    @Test
    void sshRepositoryDoesNotUseApiTokenForGitCommands() {
        ScmGitAuthService service = new ScmGitAuthService();
        ScmProviderConfig provider = provider("git-bot", "secret-token");

        List<String> command = service.applyHttpAuth(
                List.of("git", "clone", "git@example.com:org/repo.git", "/tmp/repo"),
                "git@example.com:org/repo.git",
                provider
        );

        Assertions.assertEquals(List.of("git", "clone", "git@example.com:org/repo.git", "/tmp/repo"), command);
    }

    @Test
    void httpsRepositoryUsesUsernameAndApiTokenForGitCommands() {
        ScmGitAuthService service = new ScmGitAuthService();
        ScmProviderConfig provider = provider("git-bot", "secret-token");

        List<String> command = service.applyHttpAuth(
                List.of("git", "clone", "https://example.com/org/repo.git", "/tmp/repo"),
                "https://example.com/org/repo.git",
                provider
        );

        Assertions.assertEquals("git", command.get(0));
        Assertions.assertEquals("-c", command.get(1));
        Assertions.assertTrue(command.get(2).startsWith("http.extraHeader=Authorization: Basic "));
        Assertions.assertEquals("clone", command.get(3));
    }

    @Test
    void httpsRepositoryRequiresUsernameAndApiToken() {
        ScmGitAuthService service = new ScmGitAuthService();
        ScmProviderConfig provider = provider("", "");

        ValidationException ex = Assertions.assertThrows(ValidationException.class, () -> service.validateGitCredentials(
                "https://example.com/org/repo.git",
                provider
        ));

        Assertions.assertEquals("SCM username and API token are required for HTTPS repository URL", ex.getMessage());
    }

    private ScmProviderConfig provider(String username, String token) {
        ScmProviderConfig provider = new ScmProviderConfig();
        provider.setId(UUID.randomUUID());
        provider.setName("GitHub");
        provider.setScmProvider("github");
        provider.setApiBaseUrl("https://api.github.com");
        provider.setUsername(username);
        provider.setApiToken(token);
        return provider;
    }
}
