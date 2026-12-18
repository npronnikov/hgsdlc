package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.project.port.in.ProjectSettingsCommands;
import ru.hgd.sdlc.application.settings.port.out.ScmProviderLifecycle;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.UUID;

/** Composes project and runtime settings changes under the Integration-owned SCM mutation transaction. */
@Component
public class ScmProviderLifecycleAdapter implements ScmProviderLifecycle {
    private final ProjectSettingsCommands projects;
    private final WorkerSettingQueries settings;
    private final SettingsWriteOperations writes;
    private final CatalogDestinationChangeGuard catalogGuard;

    public ScmProviderLifecycleAdapter(ProjectSettingsCommands projects, WorkerSettingQueries settings,
                                       SettingsWriteOperations writes, CatalogDestinationChangeGuard catalogGuard) {
        this.projects = projects;
        this.settings = settings;
        this.writes = writes;
        this.catalogGuard = catalogGuard;
    }

    @Override
    public void lockDestinationSettings() {
        writes.lockExecutionRevision();
    }

    @Override
    public void requireDestinationChangeAllowed(UUID providerId) {
        catalogGuard.requireProviderChangeAllowed(providerId, selectedForCatalog(providerId));
    }

    @Override
    public void detachProvider(UUID providerId, String actorId) {
        var revision = writes.lockExecutionRevision();
        boolean selected = selectedForCatalog(providerId);
        catalogGuard.requireProviderChangeAllowed(providerId, selected);
        projects.clearScmProviderId(providerId);
        if (selected) {
            writes.upsert(ScmProviderConfigService.CATALOG_SCM_PROVIDER_ID_KEY, "", actorId);
            writes.advanceExecutionRevision(revision, actorId);
        }
    }

    private boolean selectedForCatalog(UUID providerId) {
        return settings.findById(ScmProviderConfigService.CATALOG_SCM_PROVIDER_ID_KEY)
                .map(setting -> TextUtil.trimToNull(setting.getSettingValue()))
                .filter(value -> providerId.toString().equalsIgnoreCase(value))
                .isPresent();
    }
}
