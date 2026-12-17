package ru.hgd.sdlc.application.execution;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.application.catalog.CatalogTextLength;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.settings.port.out.CatalogOperationLeaseStore;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.FlowYamlParser;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.skill.result.SkillFilePayload;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.exception.CodingAgentException;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentPort;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.catalog.skill.SkillFileEntity;
import ru.hgd.sdlc.domain.catalog.skill.SkillProvider;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentProvider;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class OwnedCatalogMaterializationTest {
    private static final String SKILL = "review@1.2";
    private static final String SUBAGENT = "checker@3.0";
    private static final String INSTRUCTIONS = "# Review package\n";
    private static final String SCRIPT = "#!/bin/sh\nexit 0\n";
    private static final String DEFINITION = "description = \"Review the change\"\n";

    @TempDir
    Path root;

    private final SkillRepository skills = mock(SkillRepository.class);
    private final SubagentRepository subagents = mock(SubagentRepository.class);
    private final SettingsService settings = mock(SettingsService.class);
    private final AgentPromptBuilder prompts = mock(AgentPromptBuilder.class);
    private final SkillPackageService packages = new SkillPackageService(CatalogTextLength.CODE_POINTS);
    private final DefaultWorkspaceAdapter workspace = new DefaultWorkspaceAdapter();
    private final JsonPayloads json = new JsonPayloads(new ObjectMapper().findAndRegisterModules());
    private final CatalogContentResolver resolver = new CatalogContentResolver(packages, json);
    private final CodingAgentPort agent = new CodingAgentPort(
            skills, subagents, mock(AuditTxService.class), prompts, resolver, workspace) {
        @Override
        public String codingAgent() {
            return "codex";
        }
    };
    private final SkillVersion skill = SkillVersion.builder()
            .id(UUID.randomUUID()).canonicalName(SKILL).codingAgent(SkillProvider.CODEX)
            .scope("organization").skillMarkdown(INSTRUCTIONS).build();
    private final SubagentVersion subagent = SubagentVersion.builder()
            .canonicalName(SUBAGENT).subagentId("checker").codingAgent(SubagentProvider.CODEX)
            .scope("organization").definitionContent(DEFINITION).checksum(ChecksumUtil.sha256(DEFINITION)).build();

    @BeforeEach
    void savedVersions() {
        when(skills.findFirstByCanonicalName(SKILL)).thenReturn(Optional.of(skill));
        when(subagents.findFirstByCanonicalName(SUBAGENT)).thenReturn(Optional.of(subagent));
        when(prompts.build(any(), any(), any(), any(), any(), any()))
                .thenReturn(new AgentPromptBuilder.AgentPromptPackage(null, "prompt", "checksum"));
        var prepared = packages.prepareForSave(List.of(
                new SkillFilePayload("SKILL.md", INSTRUCTIONS, false),
                new SkillFilePayload("scripts/check.sh", SCRIPT, true),
                new SkillFilePayload("templates/review.txt", "a template", false)));
        skill.setChecksum(prepared.packageChecksum());
        when(skills.findBySkillVersionIdOrderByPathAsc(skill.getId())).thenReturn(prepared.files().stream()
                .map(file -> savedFile(file.path(), file.textContent(), file.executable())).toList());
    }

    @Test
    void writesAllDatabaseFilesAndExecutableBitsWithoutTheCatalogMirror() throws Exception {
        agent.materializeWorkspace(request(true));

        Path packageRoot = root.resolve(".codex/skills").resolve(SKILL);
        assertThat(Files.readString(packageRoot.resolve("SKILL.md"))).isEqualTo(INSTRUCTIONS);
        assertThat(Files.readString(packageRoot.resolve("scripts/check.sh"))).isEqualTo(SCRIPT);
        assertThat(Files.isExecutable(packageRoot.resolve("scripts/check.sh"))).isTrue();
        assertThat(Files.readString(packageRoot.resolve("templates/review.txt"))).isEqualTo("a template");
        assertThat(Files.isExecutable(packageRoot.resolve("templates/review.txt"))).isFalse();
        assertThat(Files.readString(root.resolve(".codex/agents/checker.toml"))).isEqualTo(DEFINITION);
        verifyNoInteractions(settings);
    }

    @Test
    void capturesAndMaterializesExactResourcesAfterCatalogDeletion() throws Exception {
        var snapshotter = new CatalogExecutionSnapshots(skills, subagents, mock(WorkflowRepository.class),
                packages, mock(FlowYamlParser.class), json, mock(JdbcTemplate.class), mock(CatalogOperationLeaseStore.class));
        var request = request(true);
        var flow = FlowModel.builder().codingAgent("codex").nodes(List.of(request.node())).build();
        String snapshot = snapshotter.captureRun(null, flow, null);
        request.run().setCatalogSnapshotJson(snapshot);
        org.mockito.Mockito.reset(skills, subagents);

        agent.materializeWorkspace(request);

        assertThat(Files.readString(root.resolve(".codex/skills").resolve(SKILL).resolve("scripts/check.sh"))).isEqualTo(SCRIPT);
        assertThat(Files.isExecutable(root.resolve(".codex/skills").resolve(SKILL).resolve("scripts/check.sh"))).isTrue();
        assertThat(Files.readString(root.resolve(".codex/agents/checker.toml"))).isEqualTo(DEFINITION);
        verifyNoInteractions(skills, subagents);
    }

    @Test
    void deferredBenchmarkCandidateCapturesResourcesFromFrozenBenchmark() throws Exception {
        var flows = mock(WorkflowRepository.class);
        var parser = mock(FlowYamlParser.class);
        var catalogLock = mock(CatalogOperationLeaseStore.class);
        var snapshotter = new CatalogExecutionSnapshots(skills, subagents, flows, packages, parser, json,
                mock(JdbcTemplate.class), catalogLock);
        var request = request(true);
        var model = FlowModel.builder().codingAgent("codex").nodes(List.of(request.node())).build();
        var flow = FlowVersion.builder().id(UUID.randomUUID()).canonicalName("benchmark@1").codingAgent("codex")
                .status(FlowStatus.PUBLISHED).flowYaml("id: benchmark\n").checksum(ChecksumUtil.sha256("id: benchmark\n")).build();
        when(flows.findFirstByCanonicalName(flow.getCanonicalName())).thenReturn(Optional.of(flow));
        when(parser.parse(flow.getFlowYaml())).thenReturn(model);
        var frozen = snapshotter.read(snapshotter.captureBenchmark(flow, List.of(SKILL), List.of(SUBAGENT)));
        org.mockito.Mockito.reset(skills, subagents, flows, catalogLock);

        String candidateSnapshot = snapshotter.captureRun(frozen.benchmarkFlow(), model, frozen);
        request.run().setCatalogSnapshotJson(candidateSnapshot);
        agent.materializeWorkspace(request);

        assertThat(Files.readString(root.resolve(".codex/skills").resolve(SKILL).resolve("scripts/check.sh"))).isEqualTo(SCRIPT);
        verifyNoInteractions(skills, subagents, flows, catalogLock);
    }

    @Test
    void rejectsMissingOrIncompleteSkillPackageEvenWhenInlineMarkdownExists() {
        when(skills.findBySkillVersionIdOrderByPathAsc(skill.getId())).thenReturn(List.of());
        assertThatThrownBy(() -> agent.materializeWorkspace(request(true)))
                .isInstanceOf(CodingAgentException.class).hasMessageContaining(SKILL);

        when(skills.findBySkillVersionIdOrderByPathAsc(skill.getId()))
                .thenReturn(List.of(savedFile("SKILL.md", INSTRUCTIONS, false)));
        assertThatThrownBy(() -> agent.materializeWorkspace(request(true)))
                .isInstanceOf(CodingAgentException.class).hasMessageContaining("checksum").hasMessageContaining(SKILL);
        verifyNoInteractions(settings);
    }

    @Test
    void refusesToMaterializeThroughAnExistingSymlink() throws Exception {
        Path otherDirectory = Files.createDirectory(root.resolve("other"));
        Files.createSymbolicLink(root.resolve(".codex"), otherDirectory);

        assertThatThrownBy(() -> agent.materializeWorkspace(request(true)))
                .isInstanceOf(CodingAgentException.class).hasMessageContaining("symbolic link");
        assertThat(otherDirectory.toFile().list()).isEmpty();
    }

    @Test
    void rejectsMissingOrChangedDatabaseSubagent() {
        subagent.setDefinitionContent(null);
        assertThatThrownBy(() -> agent.materializeWorkspace(request(true)))
                .isInstanceOf(CodingAgentException.class).hasMessageContaining(SUBAGENT);

        subagent.setDefinitionContent("changed");
        assertThatThrownBy(() -> agent.materializeWorkspace(request(true)))
                .isInstanceOf(CodingAgentException.class).hasMessageContaining("checksum").hasMessageContaining(SUBAGENT);
        verifyNoInteractions(settings);
    }

    @Test
    void rejectsDistinctSubagentVersionsWithTheSameAgentFilename() {
        var otherVersion = SubagentVersion.builder()
                .canonicalName("checker@4.0").subagentId("checker").codingAgent(SubagentProvider.CODEX)
                .definitionContent(DEFINITION).checksum(ChecksumUtil.sha256(DEFINITION)).build();
        when(subagents.findFirstByCanonicalName("checker@4.0")).thenReturn(Optional.of(otherVersion));

        assertThatThrownBy(() -> agent.materializeWorkspace(request(true, List.of(SUBAGENT, "checker@4.0"))))
                .isInstanceOf(CodingAgentException.class).hasMessageContaining(SUBAGENT).hasMessageContaining("checker@4.0");
        verifyNoInteractions(settings);
    }

    @Test
    void legacyMaterializationStillUsesInlineMarkdownWhenThereAreNoFiles() throws Exception {
        when(skills.findBySkillVersionIdOrderByPathAsc(skill.getId())).thenReturn(List.of());
        agent.materializeWorkspace(request(false));

        assertThat(Files.readString(root.resolve(".codex/skills").resolve(SKILL).resolve("SKILL.md")))
                .isEqualTo(INSTRUCTIONS);
    }

    @Test
    void readsAndVerifiesSavedFlowWithoutConsultingTheMirror() {
        var flow = FlowVersion.builder().canonicalName("review-flow@4.1").scope("organization")
                .status(FlowStatus.PUBLISHED).flowYaml("start: review\n").build();
        flow.setChecksum("sha256:" + ChecksumUtil.sha256(flow.getFlowYaml()));
        assertThat(resolver.resolveRuntimeFlowYaml(flow)).isEqualTo(flow.getFlowYaml());

        flow.setFlowYaml("start: changed\n");
        assertThatThrownBy(() -> resolver.resolveRuntimeFlowYaml(flow))
                .isInstanceOf(ValidationException.class).hasMessageContaining("checksum")
                .hasMessageContaining(flow.getCanonicalName());

        flow.setChecksum(null);
        assertThatThrownBy(() -> resolver.resolveRuntimeFlowYaml(flow))
                .isInstanceOf(ValidationException.class).hasMessageContaining("checksum")
                .hasMessageContaining(flow.getCanonicalName());

        flow.setFlowYaml(null);
        assertThatThrownBy(() -> resolver.resolveRuntimeFlowYaml(flow))
                .isInstanceOf(ValidationException.class).hasMessageContaining(flow.getCanonicalName());
        verifyNoInteractions(settings);
    }

    @Test
    void readsAnExplicitDatabaseDraftWithNoPersistedDigest() {
        var flow = FlowVersion.builder().canonicalName("draft-flow@4.1").scope("team")
                .status(FlowStatus.DRAFT).flowYaml("start: review\n").build();
        assertThat(resolver.resolveRuntimeFlowYaml(flow)).isEqualTo(flow.getFlowYaml());
        verifyNoInteractions(settings);
    }

    private SkillFileEntity savedFile(String path, String content, boolean executable) {
        return SkillFileEntity.builder()
                .skillVersionId(skill.getId()).path(path).textContent(content).executable(executable)
                .sizeBytes(content.getBytes(StandardCharsets.UTF_8).length).build();
    }

    private CodingAgentPort.MaterializationRequest request(boolean owned) {
        return request(owned, List.of(SUBAGENT));
    }

    private CodingAgentPort.MaterializationRequest request(boolean owned, List<String> subagentRefs) {
        return new CodingAgentPort.MaterializationRequest(
                RunEntity.builder().id(UUID.randomUUID()).build(),
                FlowModel.builder().codingAgent("codex").build(),
                NodeModel.builder().skillRefs(List.of(SKILL)).subagentRefs(subagentRefs).build(),
                NodeExecutionEntity.builder().id(UUID.randomUUID()).build(),
                List.of(), root, root, root.resolve("attempt"), List.of(), null, false, owned);
    }
}
