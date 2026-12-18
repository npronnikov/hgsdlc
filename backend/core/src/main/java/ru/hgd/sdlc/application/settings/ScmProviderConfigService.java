package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.project.port.in.ProjectSettingsCommands;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;
import ru.hgd.sdlc.application.settings.port.out.ScmProviderConfigRepository;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.application.settings.result.ScmProviderConfigResult;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class ScmProviderConfigService {
    public static final String CATALOG_SCM_PROVIDER_ID_KEY = "catalog.scm.provider_id";

    private final ScmProviderConfigRepository repository;
    private final ScmProviderRegistry scmProviderRegistry;
    private final ProjectSettingsCommands projectRepository;
    private final SettingsRepository settings;
    private final SettingsWriteOperations writes;
    private final CatalogDestinationChangeGuard catalogDestinationGuard;

    public ScmProviderConfigService(
            ScmProviderConfigRepository repository,
            ScmProviderRegistry scmProviderRegistry,
            ProjectSettingsCommands projectRepository,
            SettingsRepository settings,
            SettingsWriteOperations writes,
            CatalogDestinationChangeGuard catalogDestinationGuard
    ) {
        this.repository = repository;
        this.scmProviderRegistry = scmProviderRegistry;
        this.projectRepository = projectRepository;
        this.settings = settings;
        this.writes = writes;
        this.catalogDestinationGuard = catalogDestinationGuard;
    }

    @Transactional(readOnly = true)
    public List<ScmProviderConfigResult> list() {
        return repository.findAllByOrderByNameAsc().stream()
                .map(this::toResult)
                .toList();
    }

    @Transactional(readOnly = true)
    public ScmProviderConfig getRequired(UUID id) {
        return ScmProviderConfigReader.requireEnabled(getStored(id), scmProviderRegistry);
    }

    @Transactional(readOnly = true)
    public void validateExists(UUID id) {
        getStored(id);
    }

    private ScmProviderConfig getStored(UUID id) {
        return ScmProviderConfigReader.getStored(repository, id);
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
        writes.lockExecutionRevision();
        ScmProviderConfig entity = getStored(id);
        String normalizedName = requireName(name);
        assertNameAvailable(normalizedName, entity.getId());
        String normalizedProvider = scmProviderRegistry.normalizeScmProvider(scmProvider);
        String normalizedBaseUrl = scmProviderRegistry.normalizeScmApiBaseUrl(normalizedProvider, apiBaseUrl);
        if (!normalizedProvider.equals(entity.getScmProvider()) || !normalizedBaseUrl.equals(entity.getApiBaseUrl())) {
            catalogDestinationGuard.requireProviderChangeAllowed(id, isSelectedForCatalog(id));
        }
        entity.setName(normalizedName);
        entity.setScmProvider(normalizedProvider);
        entity.setApiBaseUrl(normalizedBaseUrl);
        entity.setUsername(normalize(username));
        if (apiToken != null) {
            entity.setApiToken(normalize(apiToken));
        }
        entity.setUpdatedAt(Instant.now());
        return toResult(repository.saveAndFlush(entity));
    }

    @Transactional
    public void delete(UUID id, String actorId) {
        var revision = writes.lockExecutionRevision();
        ScmProviderConfig entity = getStored(id);
        boolean selected = isSelectedForCatalog(id);
        catalogDestinationGuard.requireProviderChangeAllowed(id, selected);
        projectRepository.clearScmProviderId(entity.getId());
        if (selected) {
            writes.upsert(CATALOG_SCM_PROVIDER_ID_KEY, "", actorId);
            writes.advanceExecutionRevision(revision, actorId);
        }
        repository.delete(entity);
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

    private boolean isSelectedForCatalog(UUID providerId) {
        return settings.findById(CATALOG_SCM_PROVIDER_ID_KEY)
                .map(setting -> TextUtil.trimToNull(setting.getSettingValue()))
                .filter(value -> providerId.toString().equalsIgnoreCase(value))
                .isPresent();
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
                provider.getResourceVersion(),
                isEnabled(provider)
        );
    }

    private boolean isEnabled(ScmProviderConfig provider) {
        return ScmProviderConfigReader.isEnabled(provider, scmProviderRegistry);
    }
}
