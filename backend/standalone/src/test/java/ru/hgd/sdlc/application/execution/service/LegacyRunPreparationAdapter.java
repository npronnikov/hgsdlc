package ru.hgd.sdlc.application.execution.service;

import org.springframework.context.annotation.Conditional;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.CatalogContentResolver;
import ru.hgd.sdlc.application.execution.port.out.LegacyRunPreparation;
import ru.hgd.sdlc.application.execution.service.RunUserFilePreparation.PreparedUserFile;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

@Conditional(WorkerExecutionMode.PreviousSchema.class)
@Component
@RequiredArgsConstructor
public class LegacyRunPreparationAdapter implements LegacyRunPreparation {
    private final SettingsService settings;
    private final CatalogContentResolver catalogContent;
    private final LegacyRunCreationWorkspace workspace;

    @Override
    public String resolveFlowYaml(FlowVersion version) {
        return catalogContent.resolveFlowYaml(version);
    }

    @Override
    public boolean allowsParallelRuns() {
        return settings.isAllowParallelRuns();
    }

    @Override
    public Path resolveWorkspaceRoot(UUID runId) {
        return workspace.resolveRoot(settings.getWorkspaceRoot(), runId);
    }

    @Override
    public List<StoredUserFile> materializeUserFiles(Path runWorkspaceRoot, List<PreparedUserFile> files) {
        return workspace.materializeUserFiles(runWorkspaceRoot, files).stream()
                .map(file -> new StoredUserFile(file.entries(), file.name(), file.sizeBytes(), file.sha256()))
                .toList();
    }

    @Override
    public void deleteAfterFailedCreation(Path runWorkspaceRoot) {
        workspace.deleteAfterFailedCreation(runWorkspaceRoot);
    }
}
