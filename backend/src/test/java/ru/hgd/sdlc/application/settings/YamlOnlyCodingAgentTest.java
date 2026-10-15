package ru.hgd.sdlc.application.settings;

import static org.junit.jupiter.api.Assertions.*;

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

@SpringBootTest(classes = HgdSdlcApplication.class,
        properties = "spring.config.import=classpath:yaml-only-agent.yml")
@ActiveProfiles("test")
@Transactional
class YamlOnlyCodingAgentTest {
    @Autowired private com.fasterxml.jackson.databind.ObjectMapper mapper;
    @Autowired private ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializer mcp;
    @Autowired private ru.hgd.sdlc.application.settings.mcp.McpServerPreviewService previews;
    @Autowired private ru.hgd.sdlc.application.execution.service.RunGitReviewCore gitReview;
    @Autowired private CodingAgentCatalogService catalogService;
    @Autowired private SettingsService settings;
    @Autowired private AiNodeExecutionService aiNodes;
    @Autowired private SkillService skills;
    @Autowired private SubagentService subagents;
    @Autowired private EntityManager entityManager;
    @Autowired private RunWorkspaceBootstrap workspaceBootstrap;
    @Autowired private RunModelResolutionService models;
    @Autowired private AcpProcessLauncher launcher;
    @Autowired private ru.hgd.sdlc.application.publication.CatalogYamlWriter catalogWriter;
    @Autowired private CatalogValidationService catalogValidation;
    @TempDir Path temporaryRoot;

    @Test
    void customRuntimePathsAreExcludedFromGitReview() {
        var run = ru.hgd.sdlc.domain.execution.RunEntity.builder()
                .flowSnapshotJson("{\"coding_agent\":\"custom-acp\"}").build();
        var paths = gitReview.excludedAgentPaths(run);
        assertTrue(paths.contains(".custom-content/skills"));
        assertTrue(paths.contains(".custom-content/specialists"));
        assertTrue(paths.contains(".custom-home"));
        assertTrue(ru.hgd.sdlc.application.execution.service.RunGitReviewCore
                .isAgentWorkspacePath(".custom-home/auth.json", paths));
        assertFalse(ru.hgd.sdlc.application.execution.service.RunGitReviewCore
                .isAgentWorkspacePath(".custom-homework/readme.md", paths));
    }

    @Test
    void gitExcludesApplyOnlyToPrivatePathsWithinTheRepository() throws Exception {
        Path repository = temporaryRoot.resolve("main");
        assertEquals(0, gitExit("init", "--quiet", repository.toString()));
        ReflectionTestUtils.invokeMethod(workspaceBootstrap, "ensureRuntimeMetadataIgnored",
                repository, temporaryRoot, "custom_acp");
        Path projectFile = repository.resolve(".custom-home/auth.json");
        Files.createDirectories(projectFile.getParent());
        Files.writeString(projectFile, "ordinary project fixture");
        assertEquals(1, gitExit("-C", repository.toString(), "check-ignore", "--quiet", ".custom-home/auth.json"));

        assertEquals(0, gitExit("init", "--quiet", temporaryRoot.toString()));
        ReflectionTestUtils.invokeMethod(workspaceBootstrap, "ensureRuntimeMetadataIgnored",
                temporaryRoot, temporaryRoot, "custom_acp");
        Path runtimeFile = temporaryRoot.resolve(".custom-home/auth.json");
        Files.createDirectories(runtimeFile.getParent());
        Files.writeString(runtimeFile, "runtime fixture");
        assertEquals(0, gitExit("-C", temporaryRoot.toString(), "check-ignore", "--quiet", ".custom-home/auth.json"));
    }

    private int gitExit(String... arguments) throws Exception {
        var command = new java.util.ArrayList<String>();
        command.add("git");
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        process.getInputStream().readAllBytes();
        return process.waitFor();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"custom_acp", "qwen", "codex", "claude", "gigacode", "opencode"})
    void publishingRepositoryExamplePreservesAgentOwnedFrontmatterAndCanBeImported(String agent) throws Exception {
        User author = User.builder().id(UUID.randomUUID()).username("yaml-publish-test")
                .roles(Set.of(Role.TEAM_MEMBER)).build();
        String markdown = "---\ncustom_mode: review\nhooks:\n  custom_event: enabled\n---\nBody\n";
        var saved = skills.save(new SaveSkillCommand(
                "repository-skill", "Repository skill", "Platform metadata", "repository-skill", agent,
                "TEST", "BACK", List.of(), "code", "organization", "active", null, null, null, null,
                List.of(new SkillFilePayload("SKILL.md", markdown, false)),
                true, false, null, 0L, author)).value();

        entityManager.flush();
        entityManager.clear();
        SkillVersion persisted = entityManager.find(SkillVersion.class, saved.getId());
        assertEquals(markdown, persisted.getSkillMarkdown());
        assertEquals(ru.hgd.sdlc.domain.catalog.skill.SkillApprovalStatus.PENDING_APPROVAL, persisted.getApprovalStatus());

        String sourceDir = "skills/repository-skill/" + persisted.getVersion();
        catalogWriter.writeSkillFiles(temporaryRoot, sourceDir, persisted, agent);
        Path exportedRoot = temporaryRoot.resolve(sourceDir);
        String exportedMarkdown = Files.readString(exportedRoot.resolve("SKILL.md"));
        Map<String, Object> metadata = new com.fasterxml.jackson.databind.ObjectMapper(
                new com.fasterxml.jackson.dataformat.yaml.YAMLFactory()).readValue(
                exportedRoot.resolve("metadata.yaml").toFile(), new com.fasterxml.jackson.core.type.TypeReference<>() {});
        var exported = new ParsedMetadata(
                "skill", metadata.get("id").toString(), metadata.get("version").toString(),
                metadata.get("canonical_name").toString(), metadata.get("display_name").toString(),
                sourceDir, exportedMarkdown, metadata.get("checksum").toString(), List.of(), metadata);
        assertEquals(markdown, exportedMarkdown);
        assertDoesNotThrow(() -> catalogValidation.validateSkill(exported));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
            "qwen,name", "qwen,description", "gigacode,name", "gigacode,description",
            "opencode,name", "opencode,description", "codex,name", "codex,description",
            "claude,name", "claude,description", "custom_acp,name", "custom_acp,description"
    })
    void publishingRejectsInvalidCommonFieldsBeforeWritingSkillOrPublicationRequest(String agent, String field) {
        User author = User.builder().id(UUID.randomUUID()).username("schema-publish-test")
                .roles(Set.of(Role.TEAM_MEMBER)).build();
        String markdown = "---\n" + field + ": []\n---\nBody\n";

        assertThrows(ValidationException.class, () -> skills.save(new SaveSkillCommand(
                "invalid-common-field", "Invalid field", "Platform metadata", "invalid-common-field", agent,
                "TEST", "BACK", List.of(), "code", "organization", "active", null, null, null, null,
                List.of(new SkillFilePayload("SKILL.md", markdown, false)),
                true, false, null, 0L, author)));

        assertEquals(0L, entityManager.createQuery(
                "select count(s) from SkillVersion s where s.skillId = :id", Long.class)
                .setParameter("id", "invalid-common-field").getSingleResult());
        assertEquals(0L, entityManager.createQuery(
                "select count(r) from PublicationRequest r where r.entityId = :id", Long.class)
                .setParameter("id", "invalid-common-field").getSingleResult());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"# Work in progress", "---\nname: []\n---\nBody\n"})
    void draftCanKeepIncompleteOrInvalidFrontmatter(String markdown) {
        User author = User.builder().id(UUID.randomUUID()).username("schema-draft-test")
                .roles(Set.of(Role.TEAM_MEMBER)).build();
        var saved = skills.save(new SaveSkillCommand(
                "incomplete-draft", "Draft", "Platform metadata", "incomplete-draft", "qwen",
                "TEST", "BACK", List.of(), "code", "organization", "active", null, null, null, null,
                List.of(new SkillFilePayload("SKILL.md", markdown, false)),
                false, false, null, 0L, author)).value();

        entityManager.flush();
        entityManager.clear();
        assertEquals(markdown, entityManager.find(SkillVersion.class, saved.getId()).getSkillMarkdown());
        assertEquals(ru.hgd.sdlc.domain.catalog.skill.SkillApprovalStatus.DRAFT, saved.getApprovalStatus());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"# Missing frontmatter", "---\nname: [broken\n---\nBody", "---\n- not-an-object\n---\nBody"})
    void publishingStillRejectsMalformedFrontmatter(String markdown) {
        User author = User.builder().id(UUID.randomUUID()).username("yaml-publish-test")
                .roles(Set.of(Role.TEAM_MEMBER)).build();
        assertThrows(ValidationException.class, () -> skills.save(new SaveSkillCommand(
                "invalid-yaml-skill", "YAML skill", "Platform metadata", "invalid-yaml-skill", "custom_acp",
                "TEST", "BACK", List.of(), "code", "team", "active", null, null, null, null,
                List.of(new SkillFilePayload("SKILL.md", markdown, false)),
                true, false, null, 0L, author)));
    }

    @Test
    void yamlOnlyAgentMaterializesMcpIntoSettingsAndPreservesUnrelatedKeys() throws Exception {
        var config = mapper.readTree("{\"connection\":{\"type\":\"LOCAL_COMMAND\",\"command\":\"fixture-mcp\"}}");
        var snapshot = new ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot(1, null,
                Map.of("tools", new ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot.Setting(
                        ru.hgd.sdlc.domain.settings.mcp.McpTransport.STDIO, config, List.of())),
                Map.of("work", new ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot.NodeBinding(
                        List.of("tools"), List.of("tools"), List.of())), List.of());
        var run = ru.hgd.sdlc.domain.execution.RunEntity.builder()
                .mcpSnapshotJson(mapper.writeValueAsString(snapshot)).build();
        Path target = temporaryRoot.resolve(".custom_acp/custom-settings.json");
        Files.createDirectories(target.getParent());
        Files.writeString(target, "{\"model\":\"keep-me\",\"mcpServers\":{\"old\":{}}}");
        mcp.materialize(run, FlowModel.builder().codingAgent("custom_acp").build(),
                ru.hgd.sdlc.application.catalog.workflow.result.NodeModel.builder().id("work").build(),
                temporaryRoot, temporaryRoot);

        var rendered = mapper.readTree(Files.readString(target));
        assertEquals("keep-me", rendered.path("model").asText());
        assertEquals("fixture-mcp", rendered.path("mcpServers").path("tools").path("command").asText());
        assertFalse(rendered.path("mcpServers").has("old"));
        assertTrue(catalogService.catalog().agents().stream()
                .filter(item -> item.id().equals("custom_acp")).findFirst().orElseThrow().mcpPreviewSupported());

        var preview = previews.render(new ru.hgd.sdlc.application.settings.mcp.RenderMcpServerPreviewCommand(
                "custom-acp", "tools", config));
        assertEquals(".custom_acp/custom-settings.json", preview.path());
        assertEquals("fixture-mcp", mapper.readTree(preview.content())
                .path("mcpServers").path("tools").path("command").asText());
    }

    @Test
    void yamlOnlyAgentConfiguresEnvironmentAndInheritsOnlyMissingAuthFiles() throws Exception {
        Path source = Files.createDirectory(temporaryRoot.resolve("source-home"));
        Files.writeString(source.resolve("auth.json"), "fixture-auth");
        Files.writeString(source.resolve("config.toml"), "do not inherit");
        ProcessBuilder builder = new ProcessBuilder("bash");
        builder.environment().put("CUSTOM_HOME", source.toString());
        UUID context = UUID.randomUUID();

        ReflectionTestUtils.invokeMethod(launcher, "configureProcessEnvironment",
                builder, context, "custom_acp", temporaryRoot);

        Path target = temporaryRoot.resolve(".custom-home");
        assertEquals("yaml", builder.environment().get("CUSTOM_MODE"));
        assertEquals(target.toString(), builder.environment().get("CUSTOM_HOME"));
        assertEquals("fixture-auth", Files.readString(target.resolve("auth.json")));
        assertFalse(Files.exists(target.resolve("config.toml")));
        Files.writeString(target.resolve("auth.json"), "existing-auth");
        builder.environment().put("CUSTOM_HOME", source.toString());
        ReflectionTestUtils.invokeMethod(launcher, "configureProcessEnvironment",
                builder, context, "custom_acp", temporaryRoot);
        assertEquals("existing-auth", Files.readString(target.resolve("auth.json")));
    }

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
