package ru.hgd.sdlc.application.settings;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import ru.hgd.sdlc.domain.shared.ValidationException;

class AgentTemplateLoaderTest {

    @Test
    void descriptorFlagSelectsDefaultAndAbsentFlagIsFalse() {
        AgentTemplateLoader loader = AgentTemplateLoaderTestSupport.fromApplicationConfig(java.util.Map.of(
                "runtime.agent-descriptors.qwen.default", false,
                "runtime.agent-descriptors.codex.default", true));
        Assertions.assertEquals("codex", loader.defaultCodingAgent());
    }

    @Test
    void noDefaultFlagFailsClearly() {
        AgentTemplateLoader loader = AgentTemplateLoaderTestSupport.fromApplicationConfig(java.util.Map.of(
                "runtime.agent-descriptors.qwen.default", false));
        var error = Assertions.assertThrows(ValidationException.class, loader::defaultCodingAgent);
        Assertions.assertTrue(error.getMessage().contains("exactly one"));
    }

    @Test
    void multipleDefaultFlagsFailClearly() {
        AgentTemplateLoader loader = AgentTemplateLoaderTestSupport.fromApplicationConfig(java.util.Map.of(
                "runtime.agent-descriptors.qwen.default", true,
                "runtime.agent-descriptors.codex.default", true));
        var error = Assertions.assertThrows(ValidationException.class, loader::defaultCodingAgent);
        Assertions.assertTrue(error.getMessage().contains("exactly one"));
    }

    @Test
    void missingConfiguredCommandFailsWithPropertyName() {
        AgentTemplateLoader loader = new AgentTemplateLoader(new CodingAgentCatalogProperties());

        var error = Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ValidationException.class,
                () -> loader.defaultAgentLaunchCommand("qwen"));

        Assertions.assertEquals("Missing runtime.agent-descriptors.qwen.launch-command", error.getMessage());
    }

    @Test
    void configuredDescriptorSuppliesLaunchCommand() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
                .withUserConfiguration(AgentTemplateLoader.class, CodingAgentCatalogProperties.class)
                .withPropertyValues("runtime.agent-descriptors.qwen.launch-command=custom-qwen --acp",
                        "runtime.agent-descriptors.qwen.label=Qwen",
                        "runtime.agent-descriptors.qwen.default=true")
                .run(context -> Assertions.assertEquals("custom-qwen --acp",
                        context.getBean(AgentTemplateLoader.class).defaultAgentLaunchCommand(" QWEN ")));
    }

    @Test
    void yamlOnlyAgentAppearsInCatalog() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
                .withUserConfiguration(AgentTemplateLoader.class, CodingAgentCatalogProperties.class,
                        CodingAgentCatalogService.class)
                .withPropertyValues(
                        "runtime.agent-descriptors.custom.default=true",
                        "runtime.agent-descriptors.custom.label=Custom ACP",
                        "runtime.agent-descriptors.custom.launch-command=custom --acp",
                        "runtime.agent-descriptors.custom.subagent-language=markdown",
                        "runtime.agent-descriptors.custom.subagent-file-extension=.md",
                        "runtime.agent-descriptors.custom.subagent-template-resource=runtime/subagent-templates/markdown.md")
                .run(context -> {
                    var catalog = context.getBean(CodingAgentCatalogService.class).catalog();
                    Assertions.assertEquals("custom", catalog.defaultCodingAgent());
                    Assertions.assertEquals(java.util.List.of("custom"), catalog.agents().stream()
                            .map(CodingAgentCatalogService.Agent::id).toList());
                    Assertions.assertEquals(".custom/settings.json", catalog.agents().getFirst().settingsPath());
                });
    }

    @Test
    void claudeLaunchCommandStartsAcpServer() {
        AgentTemplateLoader loader = AgentTemplateLoaderTestSupport.fromApplicationConfig();

        Assertions.assertEquals(
                "npx -y @agentclientprotocol/claude-agent-acp",
                loader.defaultAgentLaunchCommand("claude")
        );
    }

    @Test
    void codexLaunchCommandStartsAcpServer() {
        AgentTemplateLoader loader = AgentTemplateLoaderTestSupport.fromApplicationConfig();

        Assertions.assertEquals(
                "npx -y @agentclientprotocol/codex-acp",
                loader.defaultAgentLaunchCommand("codex")
        );
    }

    @Test
    void gigacodeLaunchCommandApprovesMcpBeforeStartingNativeAcpServer() {
        AgentTemplateLoader loader = AgentTemplateLoaderTestSupport.fromApplicationConfig();

        Assertions.assertEquals(
                "gigacode mcp approve --all && gigacode --acp",
                loader.defaultAgentLaunchCommand("gigacode")
        );
    }

    @Test
    void qwenLaunchCommandApprovesMcpBeforeStartingNativeAcpServer() {
        AgentTemplateLoader loader = AgentTemplateLoaderTestSupport.fromApplicationConfig();

        Assertions.assertEquals(
                "qwen mcp approve --all && qwen --acp",
                loader.defaultAgentLaunchCommand("qwen")
        );
    }

    @Test
    void opencodeLaunchCommandStartsNativeAcpServer() {
        AgentTemplateLoader loader = AgentTemplateLoaderTestSupport.fromApplicationConfig();

        Assertions.assertEquals("opencode acp", loader.defaultAgentLaunchCommand("opencode"));
    }

    @Test
    void opencodeSettingsTemplateUsesProjectConfigSchema() {
        AgentTemplateLoader loader = AgentTemplateLoaderTestSupport.fromApplicationConfig();

        String template = loader.loadTemplate("opencode");

        Assertions.assertTrue(template.contains("https://opencode.ai/config.json"));
    }
}
