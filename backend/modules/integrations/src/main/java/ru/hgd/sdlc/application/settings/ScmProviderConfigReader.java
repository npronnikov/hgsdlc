package ru.hgd.sdlc.application.settings;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;
import ru.hgd.sdlc.application.settings.port.out.ScmProviderConfigRepository;
import ru.hgd.sdlc.application.shared.secret.SecretNotFoundException;
import ru.hgd.sdlc.application.shared.secret.SecretStorePort;
import ru.hgd.sdlc.application.shared.secret.SecretUnavailableException;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

public class ScmProviderConfigReader {
    private final ScmProviderConfigRepository repository;
    private final ScmProviderRegistry providers;
    private final SecretStorePort secretStore;

    public ScmProviderConfigReader(ScmProviderConfigRepository repository, ScmProviderRegistry providers,
            SecretStorePort secretStore) {
        this.repository = repository;
        this.providers = providers;
        this.secretStore = secretStore;
    }

    @Transactional(readOnly = true, noRollbackFor = {NotFoundException.class, ValidationException.class})
    public ScmProviderConfig getRequired(UUID id) {
        ScmProviderConfig provider = getRequiredMetadata(id);
        try {
            return resolveToken(provider);
        } catch (SecretNotFoundException missing) {
            // A concurrent rotation may have removed the reference since the configuration was read.
            ScmProviderConfig current = repository.findCurrentById(id)
                    .map(value -> requireEnabled(value, providers))
                    .orElseThrow(() -> new NotFoundException("SCM provider not found: " + id));
            if (Objects.equals(provider.getSecretRef(), current.getSecretRef())) {
                throw tokenUnavailable();
            }
            try {
                return resolveToken(current);
            } catch (SecretUnavailableException unavailable) {
                throw tokenUnavailable();
            }
        } catch (SecretUnavailableException unavailable) {
            throw tokenUnavailable();
        }
    }

    @Transactional(readOnly = true, noRollbackFor = {NotFoundException.class, ValidationException.class})
    public ScmProviderConfig getRequiredMetadata(UUID id) {
        return requireEnabled(getStored(repository, id), providers);
    }

    private ScmProviderConfig resolveToken(ScmProviderConfig provider) {
        String reference = provider.getSecretRef();
        if (reference != null) {
            provider.setApiToken(new String(secretStore.resolve(reference), StandardCharsets.UTF_8));
        }
        return provider;
    }

    private ValidationException tokenUnavailable() {
        return new ValidationException("SCM API token is unavailable");
    }

    static ScmProviderConfig getStored(ScmProviderConfigRepository repository, UUID id) {
        if (id == null) {
            throw new ValidationException("scm_provider_id is required");
        }
        return repository.findById(id)
                .orElseThrow(() -> new NotFoundException("SCM provider not found: " + id));
    }

    static ScmProviderConfig requireEnabled(ScmProviderConfig provider, ScmProviderRegistry providers) {
        if (!isEnabled(provider, providers)) {
            throw new ValidationException("SCM provider type is disabled or unsupported: " + provider.getScmProvider());
        }
        return provider;
    }

    static boolean isEnabled(ScmProviderConfig provider, ScmProviderRegistry providers) {
        return providers.availableProviders().stream()
                .anyMatch(option -> option.value().equals(provider.getScmProvider()));
    }
}
