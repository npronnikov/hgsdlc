package ru.hgd.sdlc.application.execution;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.domain.catalog.skill.SkillFileEntity;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.util.List;

@Component
@RequiredArgsConstructor
public class CatalogContentResolver {
    private final SkillPackageService skillPackages;
    private final JsonPayloads json;

    @Autowired
    private CatalogExecutionSnapshots snapshots;

    public String resolveRuntimeFlowYaml(FlowVersion version) {
        return StoredCatalogContent.resolveFlowYaml(version);
    }

    public String resolveRuntimeSubagentDefinition(SubagentVersion version) {
        return StoredCatalogContent.resolveSubagentDefinition(version);
    }

    public void verifyRuntimeSkillPackage(SkillVersion version, List<SkillFileEntity> files) {
        StoredCatalogContent.verifySkillPackage(skillPackages, version, files);
    }

    public String resolveFlowYaml(FlowVersion version) {
        return StoredCatalogContent.resolveFlowYaml(version);
    }

    public String resolveSkillMarkdown(SkillVersion version) {
        return StoredCatalogContent.requireContent(version.getSkillMarkdown(), "stored skill_markdown", version.getCanonicalName());
    }

    public String resolveSubagentDefinition(SubagentVersion version) {
        return StoredCatalogContent.requireContent(version.getDefinitionContent(), "stored definition_content", version.getCanonicalName());
    }

    public CatalogExecutionSnapshots.Snapshot readRunSnapshot(RunEntity run) {
        if (run.getCatalogSnapshotJson() == null && snapshots != null) {
            return snapshots.ensureRunSnapshot(run);
        }
        return readSnapshot(run.getCatalogSnapshotJson());
    }

    public CatalogExecutionSnapshots.Snapshot readSnapshot(String value) {
        return value == null ? null : json.parse(value, CatalogExecutionSnapshots.Snapshot.class);
    }
}
