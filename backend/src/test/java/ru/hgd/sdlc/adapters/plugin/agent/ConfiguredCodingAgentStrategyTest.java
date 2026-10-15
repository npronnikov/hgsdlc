package ru.hgd.sdlc.adapters.plugin.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.execution.AgentPromptBuilder;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.CatalogContentResolver;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentPort;
import ru.hgd.sdlc.application.execution.port.out.RunSkillMaterializerPort;
import ru.hgd.sdlc.application.settings.AgentTemplateLoaderTestSupport;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentProvider;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class ConfiguredCodingAgentStrategyTest {
    @TempDir Path workspace;

    @Test
    void yamlOnlyAgentMaterializesItsConfiguredSubagentFormatAndRunSkills() throws Exception {
        var agents = AgentTemplateLoaderTestSupport.fromApplicationConfig(Map.of(
                "runtime.agent-descriptors.custom.label", "Custom",
                "runtime.agent-descriptors.custom.launch-command", "custom --acp",
                "runtime.agent-descriptors.custom.skills-path", "./.custom-content/skills",
                "runtime.agent-descriptors.custom.subagents-path", ".unused/../.custom-content/specialists",
                "runtime.agent-descriptors.custom.subagent-file-extension", ".toml"));
        SkillRepository skills = mock(SkillRepository.class);
        SubagentRepository subagents = mock(SubagentRepository.class);
        var specialist = SubagentVersion.builder().subagentId("specialist")
                .codingAgent(SubagentProvider.from("custom")).build();
        when(subagents.findFirstByCanonicalName("specialist@1.0")).thenReturn(Optional.of(specialist));
        CatalogContentResolver content = mock(CatalogContentResolver.class);
        when(content.resolveSubagentDefinition(specialist)).thenReturn("name = \"specialist\"\n");
        AgentPromptBuilder prompts = mock(AgentPromptBuilder.class);
        when(prompts.build(any(), any(), any(), any(), anyList(), anyList()))
                .thenReturn(new AgentPromptBuilder.AgentPromptPackage(null, "Do the work", "checksum"));
        var strategy = new ConfiguredCodingAgentStrategy("custom", agents, skills, subagents,
                mock(AuditTxService.class), prompts, content, new DefaultWorkspaceAdapter());
        RunSkillMaterializerPort runSkills = mock(RunSkillMaterializerPort.class);
        strategy.setRunSkillMaterializer(runSkills);
        FlowModel flow = new FlowModel();
        flow.setCodingAgent("custom");
        NodeModel node = new NodeModel();
        node.setSubagentRefs(List.of("specialist@1.0"));
        var execution = NodeExecutionEntity.builder().id(UUID.randomUUID()).build();
        var run = RunEntity.builder().id(UUID.randomUUID()).build();

        strategy.materializeWorkspace(new CodingAgentPort.MaterializationRequest(
                run, flow, node, execution, List.of(), workspace, workspace,
                workspace.resolve("node"), List.of(), null));

        assertEquals("name = \"specialist\"\n", Files.readString(workspace.resolve(".custom-content/specialists/specialist.toml")));
        assertEquals("Do the work", Files.readString(workspace.resolve("node/prompt.md")));
        verify(runSkills).materializeRunSkills(workspace.resolve(".custom-content/skills"));
    }
}
