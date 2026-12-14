package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.settings.port.out.FirstRunCatalogReader;
import ru.hgd.sdlc.application.settings.result.ScmProviderConfigResult;

@Service
public class FirstRunSetupQuery {
    private final SystemSettingStore settings;
    private final ScmProviderConfigService providers;
    private final FirstRunCatalogReader catalog;

    public FirstRunSetupQuery(
            SystemSettingStore settings, ScmProviderConfigService providers, FirstRunCatalogReader catalog
    ) {
        this.settings = settings;
        this.providers = providers;
        this.catalog = catalog;
    }

    @Transactional(readOnly = true)
    public Status read() {
        boolean scmConfigured = providers.list().stream().anyMatch(ScmProviderConfigResult::enabled);
        boolean agentConfigured = settings.getRuntimeCodingAgentSetting()
                .filter(setting -> !setting.getSettingValue().isBlank()).isPresent()
                && settings.getDefaultCodingModel() != null;
        var catalogStatus = catalog.read(settings.getRuntimeCodingAgent());
        return new Status(scmConfigured, agentConfigured, catalogStatus.empty(), catalogStatus.compatiblePublishedFlow());
    }

    public record Status(boolean scmConfigured, boolean agentConfigured, boolean catalogEmpty, boolean compatibleFlow) {}
}
