package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;
import ru.hgd.sdlc.application.settings.port.out.ScmProviderConfigRepository;
import ru.hgd.sdlc.application.settings.result.ScmProviderConfigResult;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class ScmProviderConfigService {
    private final ScmProviderConfigRepository repository;
    private final ScmProviderRegistry scmProviderRegistry;

    public ScmProviderConfigService(
            ScmProviderConfigRepository repository,
            ScmProviderRegistry scmProviderRegistry
    ) {
        this.repository = repository;
        this.scmProviderRegistry = scmProviderRegistry;
    }

    @Transactional(readOnly = true)
    public List<ScmProviderConfigResult> list() {
        return repository.findAllByOrderByNameAsc().stream()
                .map(this::toResult)
                .toList();
    }

    @Transactional(readOnly = true)
    public ScmProviderConfig getRequired(UUID id) {
        if (id == null) {
            throw new ValidationException("scm_provider_id is required");
        }
        return repository.findById(id)
                .orElseThrow(() -> new NotFoundException("SCM provider not found: " + id));
    }

    @Transactional
    public ScmProviderConfigResult create(
            String name,
            String scmProvider,
            String apiBaseUrl,
            String username,
            String apiToken
    ) {
        String normalizedName = requireName(name);
        assertNameAvailable(normalizedName, null);
        String normalizedProvider = scmProviderRegistry.normalizeScmProvider(scmProvider);
        String normalizedBaseUrl = scmProviderRegistry.normalizeScmApiBaseUrl(normalizedProvider, apiBaseUrl);
        Instant now = Instant.now();
        ScmProviderConfig entity = new ScmProviderConfig();
        entity.setId(UUID.randomUUID());
        entity.setName(normalizedName);
        entity.setScmProvider(normalizedProvider);
        entity.setApiBaseUrl(normalizedBaseUrl);
        entity.setUsername(normalize(username));
        entity.setApiToken(normalize(apiToken));
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        return toResult(repository.saveAndFlush(entity));
    }

    @Transactional
    public ScmProviderConfigResult update(
            UUID id,
            String name,
            String scmProvider,
            String apiBaseUrl,
            String username,
            String apiToken
    ) {
        ScmProviderConfig entity = getRequired(id);
        String normalizedName = requireName(name);
        assertNameAvailable(normalizedName, entity.getId());
        String normalizedProvider = scmProviderRegistry.normalizeScmProvider(scmProvider);
        entity.setName(normalizedName);
        entity.setScmProvider(normalizedProvider);
        entity.setApiBaseUrl(scmProviderRegistry.normalizeScmApiBaseUrl(normalizedProvider, apiBaseUrl));
        entity.setUsername(normalize(username));
        if (apiToken != null) {
            entity.setApiToken(normalize(apiToken));
        }
        entity.setUpdatedAt(Instant.now());
        return toResult(repository.saveAndFlush(entity));
    }

    private void assertNameAvailable(String name, UUID currentId) {
        repository.findByNameIgnoreCase(name).ifPresent(existing -> {
            if (currentId == null || !currentId.equals(existing.getId())) {
                throw new ConflictException("SCM provider name already exists: " + name);
            }
        });
    }

    private String requireName(String name) {
        String normalized = TextUtil.trimToNull(name);
        if (normalized == null) {
            throw new ValidationException("name is required");
        }
        return normalized;
    }

    private String normalize(String value) {
        String normalized = TextUtil.trimToNull(value);
        return normalized == null ? "" : normalized;
    }

    private ScmProviderConfigResult toResult(ScmProviderConfig provider) {
        return new ScmProviderConfigResult(
                provider.getId(),
                provider.getName(),
                provider.getScmProvider(),
                provider.getApiBaseUrl(),
                provider.getUsername(),
                TextUtil.trimToNull(provider.getApiToken()) != null,
                provider.getCreatedAt(),
                provider.getUpdatedAt(),
                provider.getResourceVersion()
        );
    }
}
