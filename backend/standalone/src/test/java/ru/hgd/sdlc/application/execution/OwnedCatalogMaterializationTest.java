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
import java.util.Map;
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
    private final WorkflowRepository flows = mock(WorkflowRepository.class);
    private final FlowYamlParser parser = mock(FlowYamlParser.class);
    private final CatalogOperationLeaseStore catalogLock = mock(CatalogOperationLeaseStore.class);
    private final SettingsService settings = mock(SettingsService.class);
    private final AgentPromptBuilder prompts = mock(AgentPromptBuilder.class);
    private final SkillPackageService packages = new SkillPackageService(CatalogTextLength.CODE_POINTS);
    private final DefaultWorkspaceAdapter workspace = new DefaultWorkspaceAdapter();
    private final JsonPayloads json = new JsonPayloads(new ObjectMapper().findAndRegisterModules());
    private final CatalogExecutionSnapshots snapshots = new CatalogExecutionSnapshots(skills, subagents, flows,
            packages, parser, json, mock(JdbcTemplate.class), catalogLock);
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
    void capturesAndMaterializesExactResourcesAfterCatalogDeletion() throws Exception {
        var request = request();
        capture(request);
        org.mockito.Mockito.reset(skills, subagents);

        agent.materializeWorkspace(request);

        Path skillsRoot = root.resolve(".codex/skills");
        try (var entries = Files.list(skillsRoot)) {
            assertThat(entries).containsExactly(skillsRoot.resolve(SKILL));
        }
        Path packageRoot = skillsRoot.resolve(SKILL);
        assertThat(Files.readString(packageRoot.resolve("SKILL.md"))).isEqualTo(INSTRUCTIONS);
        assertThat(Files.readString(packageRoot.resolve("scripts/check.sh"))).isEqualTo(SCRIPT);
        assertThat(Files.isExecutable(packageRoot.resolve("scripts/check.sh"))).isTrue();
        assertThat(Files.readString(packageRoot.resolve("templates/review.txt"))).isEqualTo("a template");
        assertThat(Files.isExecutable(packageRoot.resolve("templates/review.txt"))).isFalse();
        assertThat(Files.readString(root.resolve(".codex/agents/checker.toml"))).isEqualTo(DEFINITION);
        verifyNoInteractions(skills, subagents, settings);
    }

    @Test
    void nodeWithoutSkillRefsClearsPreviousNodeSkills() throws Exception {
        var request = request();
        capture(request);
        agent.materializeWorkspace(request);

        var next = request(List.of(), List.of());
        next.run().setCatalogSnapshotJson(request.run().getCatalogSnapshotJson());
        agent.materializeWorkspace(next);

        assertThat(root.resolve(".codex/skills")).isEmptyDirectory();
    }

    @Test
    void deferredBenchmarkCandidateCapturesResourcesFromFrozenBenchmark() throws Exception {
        var request = request();
        var model = request.flowModel();
        var flow = FlowVersion.builder().id(UUID.randomUUID()).canonicalName("benchmark@1").codingAgent("codex")
                .status(FlowStatus.PUBLISHED).flowYaml("id: benchmark\n").checksum(ChecksumUtil.sha256("id: benchmark\n")).build();
        when(flows.findFirstByCanonicalName(flow.getCanonicalName())).thenReturn(Optional.of(flow));
        when(parser.parse(flow.getFlowYaml())).thenReturn(model);
        var frozen = snapshots.read(snapshots.captureBenchmark(flow, List.of(SKILL), List.of(SUBAGENT)));
        org.mockito.Mockito.reset(skills, subagents, flows, catalogLock);

        String candidateSnapshot = snapshots.captureRun(frozen.benchmarkFlow(), model, frozen);
        request.run().setCatalogSnapshotJson(candidateSnapshot);
        agent.materializeWorkspace(request);

        assertThat(Files.readString(root.resolve(".codex/skills").resolve(SKILL).resolve("scripts/check.sh"))).isEqualTo(SCRIPT);
        verifyNoInteractions(skills, subagents, flows, catalogLock);
    }

    @Test
    void captureRejectsMissingOrIncompleteSkillPackageWithoutWorkspaceChanges() {
        var request = request();
        when(skills.findBySkillVersionIdOrderByPathAsc(skill.getId())).thenReturn(List.of());
        assertThatThrownBy(() -> capture(request))
                .isInstanceOf(ValidationException.class).hasMessageContaining("checksum").hasMessageContaining(SKILL);

        when(skills.findBySkillVersionIdOrderByPathAsc(skill.getId()))
                .thenReturn(List.of(savedFile("SKILL.md", INSTRUCTIONS, false)));
        assertThatThrownBy(() -> capture(request))
                .isInstanceOf(ValidationException.class).hasMessageContaining("checksum").hasMessageContaining(SKILL);
        assertThat(root.toFile().list()).isEmpty();
        assertThat(request.run().getCatalogSnapshotJson()).isNull();
        verifyNoInteractions(settings);
    }

    @Test
    void rejectsMissingOrIncompleteSkillPackageInFrozenSnapshotEvenWhenInlineMarkdownExists() {
        var request = request();
        var snapshot = capture(request);
        var version = snapshot.skill(SKILL).version();
        org.mockito.Mockito.reset(skills, subagents);

        request.run().setCatalogSnapshotJson(json.toJson(new CatalogExecutionSnapshots.Snapshot(null,
                Map.of(SKILL, new CatalogExecutionSnapshots.SkillPackage(version, List.of())), snapshot.subagents())));
        assertThatThrownBy(() -> agent.materializeWorkspace(request))
                .isInstanceOf(CodingAgentException.class).hasMessageContaining(SKILL);

        request.run().setCatalogSnapshotJson(json.toJson(new CatalogExecutionSnapshots.Snapshot(null,
                Map.of(SKILL, new CatalogExecutionSnapshots.SkillPackage(version,
                        List.of(savedFile("SKILL.md", INSTRUCTIONS, false)))), snapshot.subagents())));
        assertThatThrownBy(() -> agent.materializeWorkspace(request))
                .isInstanceOf(CodingAgentException.class).hasMessageContaining("checksum").hasMessageContaining(SKILL);
        assertThat(root.resolve(".codex/skills").resolve(SKILL)).doesNotExist();
        verifyNoInteractions(skills, subagents, settings);
    }

    @Test
    void refusesToMaterializeThroughAnExistingSymlink() throws Exception {
        var request = request();
        capture(request);
        Path otherDirectory = Files.createDirectory(root.resolve("other"));
        Files.createSymbolicLink(root.resolve(".codex"), otherDirectory);

        assertThatThrownBy(() -> agent.materializeWorkspace(request))
                .isInstanceOf(CodingAgentException.class).hasMessageContaining("symbolic link");
        assertThat(otherDirectory.toFile().list()).isEmpty();
    }

    @Test
    void captureRejectsMissingOrChangedDatabaseSubagentWithoutWorkspaceChanges() {
        var request = request();
        subagent.setDefinitionContent(null);
        assertThatThrownBy(() -> capture(request))
                .isInstanceOf(ValidationException.class).hasMessageContaining(SUBAGENT);

        subagent.setDefinitionContent("changed");
        assertThatThrownBy(() -> capture(request))
                .isInstanceOf(ValidationException.class).hasMessageContaining("checksum").hasMessageContaining(SUBAGENT);
        assertThat(root.toFile().list()).isEmpty();
        assertThat(request.run().getCatalogSnapshotJson()).isNull();
        verifyNoInteractions(settings);
    }

    @Test
    void rejectsMissingOrChangedSubagentInFrozenSnapshot() {
        var request = request();
        var snapshot = capture(request);
        var saved = snapshot.subagent(SUBAGENT);
        org.mockito.Mockito.reset(skills, subagents);

        saved.setDefinitionContent(null);
        request.run().setCatalogSnapshotJson(json.toJson(snapshot));
        assertThatThrownBy(() -> agent.materializeWorkspace(request))
                .isInstanceOf(CodingAgentException.class).hasMessageContaining(SUBAGENT);

        saved.setDefinitionContent("changed");
        request.run().setCatalogSnapshotJson(json.toJson(snapshot));
        assertThatThrownBy(() -> agent.materializeWorkspace(request))
                .isInstanceOf(CodingAgentException.class).hasMessageContaining("checksum").hasMessageContaining(SUBAGENT);
        assertThat(root.resolve(".codex/agents/checker.toml")).doesNotExist();
        verifyNoInteractions(skills, subagents, settings);
    }

    @Test
    void rejectsDistinctSubagentVersionsWithTheSameAgentFilename() {
        var otherVersion = SubagentVersion.builder()
                .canonicalName("checker@4.0").subagentId("checker").codingAgent(SubagentProvider.CODEX)
                .definitionContent(DEFINITION).checksum(ChecksumUtil.sha256(DEFINITION)).build();
        when(subagents.findFirstByCanonicalName("checker@4.0")).thenReturn(Optional.of(otherVersion));

        var request = request(List.of(SUBAGENT, "checker@4.0"));
        capture(request);
        assertThatThrownBy(() -> agent.materializeWorkspace(request))
                .isInstanceOf(CodingAgentException.class).hasMessageContaining(SUBAGENT).hasMessageContaining("checker@4.0");
        verifyNoInteractions(settings);
    }

    @Test
    void verifiedInlineOnlySkillIsCapturedAndMaterializedFromCurrentSnapshot() throws Exception {
        skill.setChecksum(ChecksumUtil.sha256(INSTRUCTIONS));
        when(skills.findBySkillVersionIdOrderByPathAsc(skill.getId())).thenReturn(List.of());
        var request = request();
        var snapshot = capture(request);
        assertThat(snapshot.skill(SKILL).files()).singleElement().satisfies(file -> {
            assertThat(file.getPath()).isEqualTo("SKILL.md");
            assertThat(file.getTextContent()).isEqualTo(INSTRUCTIONS);
            assertThat(file.isExecutable()).isFalse();
        });
        org.mockito.Mockito.reset(skills, subagents);

        agent.materializeWorkspace(request);

        Path instructions = root.resolve(".codex/skills").resolve(SKILL).resolve("SKILL.md");
        assertThat(Files.readString(instructions)).isEqualTo(INSTRUCTIONS);
        assertThat(Files.isExecutable(instructions)).isFalse();
        verifyNoInteractions(skills, subagents);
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

    private CatalogExecutionSnapshots.Snapshot capture(CodingAgentPort.MaterializationRequest request) {
        String snapshot = snapshots.captureRun(null, request.flowModel(), null);
        request.run().setCatalogSnapshotJson(snapshot);
        return snapshots.read(snapshot);
    }

    private CodingAgentPort.MaterializationRequest request() {
        return request(List.of(SUBAGENT));
    }

    private CodingAgentPort.MaterializationRequest request(List<String> subagentRefs) {
        return request(List.of(SKILL), subagentRefs);
    }

    private CodingAgentPort.MaterializationRequest request(List<String> skillRefs, List<String> subagentRefs) {
        var node = NodeModel.builder().skillRefs(skillRefs).subagentRefs(subagentRefs).build();
        return new CodingAgentPort.MaterializationRequest(
                RunEntity.builder().id(UUID.randomUUID()).build(),
                FlowModel.builder().codingAgent("codex").nodes(List.of(node)).build(),
                node, NodeExecutionEntity.builder().id(UUID.randomUUID()).build(),
                List.of(), root, root, root.resolve("attempt"), List.of(), null, false);
    }
}
