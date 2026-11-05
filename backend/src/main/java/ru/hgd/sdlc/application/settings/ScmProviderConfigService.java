package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;
import ru.hgd.sdlc.application.settings.port.out.ScmProviderConfigRepository;
import ru.hgd.sdlc.application.settings.result.ScmProviderConfigResult;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.application.shared.validation.CatalogStorageRules;
import ru.hgd.sdlc.application.shared.validation.ViolationCollector;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class ScmProviderConfigService {
    private final ScmProviderConfigRepository repository;
    private final ScmProviderRegistry scmProviderRegistry;
    private final ProjectRepository projectRepository;
    private final SystemSettingStore systemSettingStore;

    public ScmProviderConfigService(
            ScmProviderConfigRepository repository,
            ScmProviderRegistry scmProviderRegistry,
            ProjectRepository projectRepository,
            SystemSettingStore systemSettingStore
    ) {
        this.repository = repository;
        this.scmProviderRegistry = scmProviderRegistry;
        this.projectRepository = projectRepository;
        this.systemSettingStore = systemSettingStore;
    }

    @Transactional(readOnly = true)
    public List<ScmProviderConfigResult> list() {
        return repository.findAllByOrderByNameAsc().stream()
                .map(this::toResult)
                .toList();
    }

    @Transactional(readOnly = true)
    public ScmProviderConfig getRequired(UUID id) {
        ScmProviderConfig provider = getStored(id);
        if (!isEnabled(provider)) {
            throw new ValidationException("SCM provider type is disabled or unsupported: " + provider.getScmProvider());
        }
        return provider;
    }

    @Transactional(readOnly = true)
    public void validateExists(UUID id) {
        getStored(id);
    }

    private ScmProviderConfig getStored(UUID id) {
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
        validateStorage(entity);
        try {
            return toResult(repository.saveAndFlush(entity));
        } catch (org.springframework.dao.DataIntegrityViolationException ex) {
            throw classifyNameConflict(ex, normalizedName);
        }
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
        ScmProviderConfig entity = getStored(id);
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
        validateStorage(entity);
        try {
            return toResult(repository.saveAndFlush(entity));
        } catch (org.springframework.dao.DataIntegrityViolationException ex) {
            throw classifyNameConflict(ex, normalizedName);
        }
    }

    /**
     * P02: только известное ограничение uq_scm_providers_name (конкурентный
     * create того же имени) становится конфликтом; неизвестные integrity-сбои
     * не маскируются.
     */
    private ConflictException classifyNameConflict(
            org.springframework.dao.DataIntegrityViolationException ex, String name) {
        Throwable root = ex.getMostSpecificCause();
        String detail = root.getMessage() == null
                ? ""
                : root.getMessage().toLowerCase(java.util.Locale.ROOT);
        if (detail.contains("uq_scm_providers_name")) {
            return new ConflictException("SCM provider name already exists: " + name);
        }
        throw ex;
    }

    @Transactional
    public void delete(UUID id, String actorId) {
        ScmProviderConfig entity = getStored(id);
        projectRepository.clearScmProviderId(entity.getId());
        clearCatalogProviderIfSelected(entity.getId(), actorId);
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

    /** V07: name/username 255, api_base_url 1024 — до записи; секрет не отражается. */
    private void validateStorage(ScmProviderConfig entity) {
        ViolationCollector storage = new ViolationCollector();
        CatalogStorageRules.text(storage, "/name", "name", entity.getName(), 255);
        CatalogStorageRules.text(storage, "/username", "username", entity.getUsername(), 255);
        CatalogStorageRules.text(storage, "/api_base_url", "api_base_url", entity.getApiBaseUrl(), 1024);
        storage.throwIfAny();
    }

    private String normalize(String value) {
        String normalized = TextUtil.trimToNull(value);
        return normalized == null ? "" : normalized;
    }

    private void clearCatalogProviderIfSelected(UUID providerId, String actorId) {
        systemSettingStore.findSetting(SettingsService.CATALOG_SCM_PROVIDER_ID_KEY)
                .map(setting -> TextUtil.trimToNull(setting.getSettingValue()))
                .filter(value -> providerId.toString().equalsIgnoreCase(value))
                .ifPresent(value -> systemSettingStore.upsert(
                        SettingsService.CATALOG_SCM_PROVIDER_ID_KEY,
                        "",
                        actorId
                ));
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
        return scmProviderRegistry.availableProviders().stream()
                .anyMatch(option -> option.value().equals(provider.getScmProvider()));
    }
}
