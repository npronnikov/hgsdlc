package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.application.settings.port.out.CatalogScmProviderLookup;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

@Service
public class CatalogScmProviderResolver implements CatalogScmProviderLookup {

    private final RuntimeSettingsAssembler runtimeSettings;
    private final ScmProviderConfigReader providers;

    public CatalogScmProviderResolver(
            RuntimeSettingsAssembler runtimeSettings,
            ScmProviderConfigReader providers
    ) {
        this.runtimeSettings = runtimeSettings;
        this.providers = providers;
    }

    @Transactional(readOnly = true)
    public ScmProviderConfig resolveRequired() {
        UUID providerId = runtimeSettings.getRuntimeSettings().catalogScmProviderId();
        if (providerId == null) {
            throw new ValidationException("catalog_scm_provider_id is required for catalog publication");
        }
        return resolveRequired(providerId);
    }

    public ScmProviderConfig resolveRequired(UUID providerId) {
        return providers.getRequired(providerId);
    }
}
