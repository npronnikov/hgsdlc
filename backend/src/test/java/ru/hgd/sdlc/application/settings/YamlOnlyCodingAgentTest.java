package ru.hgd.sdlc.application.settings;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.adapters.plugin.agent.acp.AcpProcessLauncher;
import ru.hgd.sdlc.application.catalog.skill.SkillService;
import ru.hgd.sdlc.application.catalog.skill.command.SaveSkillCommand;
import ru.hgd.sdlc.application.catalog.skill.result.SkillFilePayload;
import ru.hgd.sdlc.application.catalog.subagent.SubagentService;
import ru.hgd.sdlc.application.catalog.subagent.command.SaveSubagentCommand;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.port.out.CodingAgentPort;
import ru.hgd.sdlc.application.execution.service.AiNodeExecutionService;
import ru.hgd.sdlc.application.execution.service.RunModelResolutionService;
import ru.hgd.sdlc.application.execution.support.RunWorkspaceBootstrap;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.support.AcpShellFixture;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = HgdSdlcApplication.class,
        properties = "spring.config.import=classpath:yaml-only-agent.yml")
@ActiveProfiles("test")
@Transactional
class YamlOnlyCodingAgentTest {
    @Autowired private CodingAgentCatalogService catalogService;
    @Autowired private SettingsService settings;
    @Autowired private AiNodeExecutionService aiNodes;
    @Autowired private SkillService skills;
    @Autowired private SubagentService subagents;
    @Autowired private EntityManager entityManager;
    @Autowired private RunWorkspaceBootstrap workspaceBootstrap;
    @Autowired private RunModelResolutionService models;
    @Autowired private AcpProcessLauncher launcher;
    @TempDir Path temporaryRoot;

    @Test
    void yamlOnlyAgentCanBeSelectedPersistedAndLaunched() throws Exception {
        String agent = "custom_acp";
        assertEquals(agent, catalogService.catalog().defaultCodingAgent());
        assertEquals(agent, settings.getRuntimeCodingAgent());
        assertTrue(settings.isSupportedCodingAgent("custom-acp"));
        assertFalse(settings.isSupportedCodingAgent("not-configured"));
        assertThrows(ValidationException.class,
                () -> settings.updateRuntimeCodingAgent("not-configured", "test"));
        assertEquals("custom-acp --acp", settings.getRuntimeAgentLaunchCommand(agent));
        var descriptor = catalogService.catalog().agents().stream()
                .filter(item -> agent.equals(item.id())).findFirst().orElseThrow();
        assertEquals(".custom_acp/custom-settings.json", descriptor.settingsPath());
        assertEquals("toml", descriptor.subagentLanguage());
        assertEquals("e2e-default", models.loadModels(agent).getFirst().modelId());

        FlowModel flow = new FlowModel();
        flow.setCodingAgent(agent);
        CodingAgentPort strategy = ReflectionTestUtils.invokeMethod(aiNodes, "resolveCodingAgentStrategy", flow);
        assertNotNull(strategy, "Spring must inject the strategies created from YAML");
        assertEquals(agent, strategy.codingAgent());
        assertEquals("CUSTOM.md", strategy.rulesFileName());

        User admin = User.builder().id(UUID.randomUUID()).username("yaml-test")
                .roles(Set.of(Role.ADMIN)).build();
        var skill = skills.save(new SaveSkillCommand(
                "yaml-skill", "YAML skill", "Skill for a configured agent", "yaml-skill", agent,
                "TEST", "BACK", List.of(), "code", "team", "active", null, null, null, null,
                List.of(new SkillFilePayload("SKILL.md", "# YAML skill\n", false)),
                false, false, null, 0L, admin)).value();
        var subagent = subagents.save(new SaveSubagentCommand(
                "yaml-subagent", "YAML subagent", "Subagent for a configured agent", "yaml-subagent", agent,
                "TEST", "BACK", List.of(), "team", "active", null, null, null, null,
                "name = \"yaml-subagent\"\n", false, false, null, 0L, admin)).value();
        entityManager.flush();
        entityManager.clear();
        assertEquals("CUSTOM_ACP", entityManager.find(SkillVersion.class, skill.getId()).getCodingAgent().name());
        assertEquals("CUSTOM_ACP", entityManager.find(SubagentVersion.class, subagent.getId()).getCodingAgent().name());

        settings.updateRuntimeAgentSettingsJsonEnabled(agent, true, "test");
        settings.updateRuntimeAgentSettingsJson(agent, "{\"custom\":true}", "test");
        Path workspace = temporaryRoot.resolve("workspace");
        Path settingsFile = workspaceBootstrap.materializeAgentSettingsJson(agent, workspace);
        assertEquals(workspace.resolve(".custom_acp/custom-settings.json"), settingsFile);
        assertEquals("{\"custom\":true}", Files.readString(settingsFile));

        Path fixtureRoot = temporaryRoot.resolve("fixture");
        Files.createDirectories(fixtureRoot);
        settings.updateRuntimeAgentLaunchCommand(agent, AcpShellFixture.command(fixtureRoot, "success"), "test");
        var started = launcher.start(agent, workspace, UUID.randomUUID(), List.of(), Map.of(), Duration.ofSeconds(5));
        try {
            var session = started.connection().newSession(workspace, Duration.ofSeconds(5));
            assertEquals("fixture-model", session.models().availableModels().getFirst().modelId());
        } finally {
            launcher.stop(started);
            AcpShellFixture.cleanup(fixtureRoot);
        }
    }
}
