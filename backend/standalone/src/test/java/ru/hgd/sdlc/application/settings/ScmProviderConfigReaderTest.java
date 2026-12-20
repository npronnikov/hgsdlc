package ru.hgd.sdlc.application.settings;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.publication.BitbucketScmApiClient;
import ru.hgd.sdlc.application.publication.ScmApiClientRouter;
import ru.hgd.sdlc.application.settings.port.out.ScmProviderConfigRepository;
import ru.hgd.sdlc.application.shared.secret.SecretNotFoundException;
import ru.hgd.sdlc.application.shared.secret.SecretStorePort;
import ru.hgd.sdlc.application.shared.secret.SecretUnavailableException;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.testsupport.ScmProviderTestProperties;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class ScmProviderConfigReaderTest {
    private final UUID id = UUID.randomUUID();
    private final ScmProviderConfigRepository repository = mock(ScmProviderConfigRepository.class);
    private final SecretStorePort secretStore = mock(SecretStorePort.class);
    private final ScmProviderConfigReader reader = new ScmProviderConfigReader(repository,
            new ScmApiClientRouter(List.of(new BitbucketScmApiClient(ScmProviderTestProperties.create()))), secretStore);
    private final ScmProviderConfig original = config("old-ref", "old-bot");

    @BeforeEach
    void originalConfigIsCached() {
        when(repository.findById(id)).thenReturn(Optional.of(original));
    }

    @Test
    void metadataDoesNotResolveSecret() {
        assertThat(reader.getRequiredMetadata(id).getSecretRef()).isEqualTo("old-ref");
        verifyNoInteractions(secretStore);
    }

    @Test
    void clearedReferenceReturnsCurrentMetadataWithoutToken() {
        missingOldSecret();
        when(repository.findCurrentById(id)).thenReturn(Optional.of(config(null, "new-bot")));

        assertThat(reader.getRequired(id)).satisfies(config -> {
            assertThat(config.getUsername()).isEqualTo("new-bot");
            assertThat(config.getApiToken()).isEmpty();
        });
        verify(secretStore).resolve("old-ref");
        verifyNoMoreInteractions(secretStore);
    }

    @Test
    void deletedProviderReturnsNotFound() {
        missingOldSecret();
        when(repository.findCurrentById(id)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> reader.getRequired(id)).isInstanceOf(NotFoundException.class);
        verify(secretStore).resolve("old-ref");
        verifyNoMoreInteractions(secretStore);
    }

    @Test
    void unchangedMissingReferenceIsUnavailable() {
        missingOldSecret();
        when(repository.findCurrentById(id)).thenReturn(Optional.of(original));

        assertThatThrownBy(() -> reader.getRequired(id)).isInstanceOf(ValidationException.class)
                .hasMessage("SCM API token is unavailable");
        verify(secretStore).resolve("old-ref");
        verifyNoMoreInteractions(secretStore);
    }

    @Test
    void secondConcurrentRotationDoesNotCauseAnotherRetry() {
        missingOldSecret();
        when(repository.findCurrentById(id)).thenReturn(Optional.of(config("new-ref", "new-bot")));
        when(secretStore.resolve("new-ref")).thenThrow(new SecretNotFoundException("missing"));

        assertThatThrownBy(() -> reader.getRequired(id)).isInstanceOf(ValidationException.class)
                .hasMessage("SCM API token is unavailable");
        verify(repository).findCurrentById(id);
        verify(secretStore).resolve("old-ref");
        verify(secretStore).resolve("new-ref");
        verifyNoMoreInteractions(secretStore);
    }

    @Test
    void rotatedReferenceUsesAllCurrentMetadata() {
        missingOldSecret();
        ScmProviderConfig replacement = config("new-ref", "new-bot");
        replacement.setApiBaseUrl("https://replacement.example.com");
        replacement.setResourceVersion(2);
        when(repository.findCurrentById(id)).thenReturn(Optional.of(replacement));
        when(secretStore.resolve("new-ref")).thenReturn("new-token".getBytes(StandardCharsets.UTF_8));

        assertThat(reader.getRequired(id)).satisfies(config -> {
            assertThat(config.getUsername()).isEqualTo("new-bot");
            assertThat(config.getApiBaseUrl()).isEqualTo("https://replacement.example.com");
            assertThat(config.getResourceVersion()).isEqualTo(2);
            assertThat(config.getApiToken()).isEqualTo("new-token");
        });
    }

    @Test
    void corruptSecretDoesNotCauseMetadataRetry() {
        when(secretStore.resolve("old-ref")).thenThrow(new SecretUnavailableException("decrypt failed"));
        assertThatThrownBy(() -> reader.getRequired(id)).isInstanceOf(ValidationException.class)
                .hasMessage("SCM API token is unavailable");
        verify(repository, never()).findCurrentById(any());
    }

    private void missingOldSecret() {
        when(secretStore.resolve("old-ref")).thenThrow(new SecretNotFoundException("missing"));
    }

    private ScmProviderConfig config(String reference, String username) {
        return ScmProviderConfig.builder().id(id).name("SCM").scmProvider("bitbucket")
                .apiBaseUrl("https://example.com").username(username).secretRef(reference).build();
    }
}
