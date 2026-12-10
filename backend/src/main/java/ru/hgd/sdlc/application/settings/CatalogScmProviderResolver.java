package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

@Service
public class CatalogScmProviderResolver {

    private final SettingsService settingsService;
    private final ScmProviderConfigService scmProviderConfigService;

    public CatalogScmProviderResolver(
            SettingsService settingsService,
            ScmProviderConfigService scmProviderConfigService
    ) {
        this.settingsService = settingsService;
        this.scmProviderConfigService = scmProviderConfigService;
    }

    @Transactional(readOnly = true)
    public ScmProviderConfig resolveRequired() {
        UUID providerId = settingsService.getRuntimeSettings().catalogScmProviderId();
        if (providerId == null) {
            throw new ValidationException("catalog_scm_provider_id is required for catalog publication");
        }
        return resolveRequired(providerId);
    }

    public ScmProviderConfig resolveRequired(UUID providerId) {
        return scmProviderConfigService.getRequired(providerId);
    }
}
