package ru.hgd.sdlc.application.settings;

import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;
import ru.hgd.sdlc.application.settings.port.out.ScmProviderConfigRepository;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

public class ScmProviderConfigReader {
    private final ScmProviderConfigRepository repository;
    private final ScmProviderRegistry providers;

    public ScmProviderConfigReader(ScmProviderConfigRepository repository, ScmProviderRegistry providers) {
        this.repository = repository;
        this.providers = providers;
    }

    @Transactional(readOnly = true)
    public ScmProviderConfig getRequired(UUID id) {
        return requireEnabled(getStored(repository, id), providers);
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
