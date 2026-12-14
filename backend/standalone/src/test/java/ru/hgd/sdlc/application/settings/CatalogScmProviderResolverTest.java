package ru.hgd.sdlc.application.settings;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

class CatalogScmProviderResolverTest {

    @Test
    void resolvesOnlyProviderSelectedByCatalogProviderId() {
        UUID providerId = UUID.randomUUID();
        RuntimeSettingsAssembler settingsService = Mockito.mock(RuntimeSettingsAssembler.class);
        SettingsService.RuntimeSettings settings = Mockito.mock(SettingsService.RuntimeSettings.class);
        ScmProviderConfigReader providerService = Mockito.mock(ScmProviderConfigReader.class);
        ScmProviderConfig provider = new ScmProviderConfig();
        provider.setId(providerId);
        Mockito.when(settingsService.getRuntimeSettings()).thenReturn(settings);
        Mockito.when(settings.catalogScmProviderId()).thenReturn(providerId);
        Mockito.when(providerService.getRequired(providerId)).thenReturn(provider);

        CatalogScmProviderResolver resolver = new CatalogScmProviderResolver(settingsService, providerService);

        Assertions.assertSame(provider, resolver.resolveRequired());
    }

    @Test
    void rejectsMissingCatalogProviderIdWithoutLegacyFallback() {
        RuntimeSettingsAssembler settingsService = Mockito.mock(RuntimeSettingsAssembler.class);
        SettingsService.RuntimeSettings settings = Mockito.mock(SettingsService.RuntimeSettings.class);
        Mockito.when(settingsService.getRuntimeSettings()).thenReturn(settings);
        CatalogScmProviderResolver resolver = new CatalogScmProviderResolver(
                settingsService,
                Mockito.mock(ScmProviderConfigReader.class)
        );

        ValidationException ex = Assertions.assertThrows(ValidationException.class, resolver::resolveRequired);

        Assertions.assertEquals("catalog_scm_provider_id is required for catalog publication", ex.getMessage());
    }
}
