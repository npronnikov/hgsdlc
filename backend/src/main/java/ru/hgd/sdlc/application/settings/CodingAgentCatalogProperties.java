package ru.hgd.sdlc.application.settings;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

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
}
