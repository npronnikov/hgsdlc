package ru.hgd.sdlc.application.settings;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
@ConfigurationProperties(prefix = "runtime")
@Getter
@Setter
public class CodingAgentCatalogProperties {
    private Map<String, Descriptor> agentDescriptors = Map.of();

    @Getter
    @Setter
    public static class Descriptor {
        @Getter(lombok.AccessLevel.NONE)
        @Setter(lombok.AccessLevel.NONE)
        private boolean defaultAgent;
        private String label;
        private String launchCommand;
        private String rulesFile = "AGENTS.md";
        private String settingsPath;
        private String skillsPath;
        private String subagentsPath;
        private List<String> privatePaths;
        private List<FrontmatterField> skillFrontmatter = List.of();
        private Mcp mcp = new Mcp();
        private ProcessSettings process = new ProcessSettings();
        private EventFormat logFormat = EventFormat.PLAIN;
        private EventFormat usageFormat = EventFormat.PLAIN;
        private String settingsTemplateResource;
        private String skillTemplateResource = "runtime/skill-template.md";
        private String rulesTemplateResource;
        private String subagentLanguage = "markdown";
        private String subagentFileExtension = ".md";
        private String subagentTemplateResource = "runtime/subagent-templates/markdown.md";

        public boolean isDefault() {
            return defaultAgent;
        }

        public void setDefault(boolean value) {
            defaultAgent = value;
        }
    }

    public enum McpFormat { NONE, ALLOWED_JSON, STRICT_JSON, TOML }

    public enum EventFormat { PLAIN, MESSAGE_JSON, CONTENT_JSON, ITEM_JSON, EVENT_JSON, ACP }

    @Getter
    @Setter
    public static class FrontmatterField {
        private String field;
        private String meaning;
        private boolean required;
    }

    @Getter
    @Setter
    public static class Mcp {
        private McpFormat format = McpFormat.NONE;
        private String path;
        private List<String> cliArgs = List.of();
        private List<String> mergeSections = List.of();
    }

    @Getter
    @Setter
    public static class ProcessSettings {
        private Map<String, String> environment = Map.of();
        private String homeEnv;
        private String homePath;
        private String inheritedHome;
        private List<String> inheritFiles = List.of();
    }
}
