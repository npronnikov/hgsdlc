package ru.hgd.sdlc.application.settings;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

@Component
@RequiredArgsConstructor
public class AgentTemplateLoader {
    private final CodingAgentCatalogProperties properties;

    @PostConstruct
    public void validateConfiguration() {
        defaultCodingAgent();
        for (String id : supportedAgents()) {
            var descriptor = descriptor(id);
            if (descriptor.getLabel() == null || descriptor.getLabel().isBlank()) {
                throw new ValidationException("Missing runtime.agent-descriptors." + id + ".label");
            }
            defaultAgentLaunchCommand(id);
            rulesFile(id);
            settingsPath(Path.of(""), id);
            subagentFileExtension(id);
            if (descriptor.getSubagentLanguage() == null || descriptor.getSubagentLanguage().isBlank()) {
                throw new ValidationException("Missing subagent-language for " + id);
            }
            requireResource(descriptor.getSubagentTemplateResource());
            requireResource(descriptor.getSkillTemplateResource());
            if (descriptor.getSettingsTemplateResource() != null) {
                requireResource(descriptor.getSettingsTemplateResource());
            }
            if (descriptor.getRulesTemplateResource() != null) {
                requireResource(descriptor.getRulesTemplateResource());
            }
        }
    }

    private void requireResource(String resource) {
        if (resource == null || resource.isBlank() || !new ClassPathResource(resource).exists()) {
            throw new ValidationException("Agent template resource not found: " + resource);
        }
    }

    public String defaultCodingAgent() {
        List<String> defaults = supportedAgents().stream()
                .filter(id -> descriptor(id).isDefault()).toList();
        if (defaults.size() != 1) {
            throw new ValidationException("runtime.agent-descriptors must have exactly one agent with default: true");
        }
        return defaults.getFirst();
    }

    public List<String> supportedAgents() {
        List<String> ids = properties.getAgentDescriptors().keySet().stream()
                .map(this::normalizeCodingAgent).sorted().toList();
        if (ids.stream().distinct().count() != ids.size()) {
            throw new ValidationException("Duplicate coding_agent identifiers in runtime.agent-descriptors");
        }
        return ids;
    }

    public boolean isSupported(String codingAgent) {
        if (codingAgent == null || codingAgent.isBlank()) {
            return false;
        }
        try {
            descriptor(codingAgent);
            return true;
        } catch (ValidationException ex) {
            return false;
        }
    }

    public CodingAgentCatalogProperties.Descriptor descriptor(String codingAgent) {
        String id = normalizeCodingAgent(codingAgent);
        var descriptor = properties.getAgentDescriptors().entrySet().stream()
                .filter(entry -> normalizeCodingAgent(entry.getKey()).equals(id))
                .map(java.util.Map.Entry::getValue).findFirst().orElse(null);
        if (descriptor == null) {
            throw new ValidationException("Unsupported coding_agent: " + codingAgent);
        }
        return descriptor;
    }

    public String requireSupported(String codingAgent) {
        descriptor(codingAgent);
        return normalizeCodingAgent(codingAgent);
    }

    public Path settingsPath(Path root, String codingAgent) {
        String configured = descriptor(codingAgent).getSettingsPath();
        return root.resolve(relativePath(configured == null || configured.isBlank()
                ? "." + normalizeCodingAgent(codingAgent) + "/settings.json" : configured));
    }

    public String rulesFile(String codingAgent) {
        return relativePath(descriptor(codingAgent).getRulesFile()).toString();
    }

    public String subagentFileExtension(String codingAgent) {
        String extension = descriptor(codingAgent).getSubagentFileExtension();
        if (extension == null || !extension.matches("\\.[a-zA-Z0-9]+")) {
            throw new ValidationException("Invalid subagent-file-extension for " + codingAgent);
        }
        return extension;
    }

    private Path relativePath(String value) {
        if (value == null || value.isBlank()) {
            throw new ValidationException("Agent file path is required");
        }
        Path path = Path.of(value);
        if (path.isAbsolute() || path.normalize().startsWith("..")) {
            throw new ValidationException("Agent file path must stay within workspace: " + value);
        }
        return path;
    }

    public String agentLaunchCommandKey(String codingAgent) {
        return SettingsService.AGENT_LAUNCH_COMMAND_KEY_PREFIX + normalizeCodingAgent(codingAgent);
    }

    public String agentSettingsJsonEnabledKey(String codingAgent) {
        return SettingsService.AGENT_SETTINGS_JSON_ENABLED_KEY_PREFIX + normalizeCodingAgent(codingAgent);
    }

    public String agentSettingsJsonKey(String codingAgent) {
        return SettingsService.AGENT_SETTINGS_JSON_KEY_PREFIX + normalizeCodingAgent(codingAgent);
    }

    public String agentSettingsJsonTemplateResourcePath(String codingAgent) {
        return descriptor(codingAgent).getSettingsTemplateResource();
    }

    public String defaultAgentLaunchCommand(String codingAgent) {
        String normalized = normalizeCodingAgent(codingAgent);
        String command = isSupported(normalized) ? descriptor(normalized).getLaunchCommand() : null;
        if (command == null || command.isBlank()) {
            throw new ValidationException("Missing runtime.agent-descriptors." + normalized + ".launch-command");
        }
        return command;
    }

    public String loadTemplate(String codingAgent) {
        String normalizedAgent = normalizeCodingAgent(codingAgent);
        String resourcePath = agentSettingsJsonTemplateResourcePath(normalizedAgent);
        if (resourcePath == null || resourcePath.isBlank()) {
            return "{\n}\n";
        }
        return loadClasspathResource(resourcePath);
    }

    private String loadClasspathResource(String path) {
        ClassLoader classLoader = AgentTemplateLoader.class.getClassLoader();
        try (InputStream inputStream = classLoader.getResourceAsStream(path)) {
            if (inputStream == null) {
                throw new ValidationException("Agent template resource not found: " + path);
            }
            return new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new ValidationException("Failed to load resource: " + path);
        }
    }

    private String normalizeCodingAgent(String codingAgent) {
        if (codingAgent == null || codingAgent.isBlank()) {
            throw new ValidationException("coding_agent is required");
        }
        String id = codingAgent.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        if (!id.matches("[a-z][a-z0-9_]{0,63}")) {
            throw new ValidationException("Invalid coding_agent: " + codingAgent);
        }
        return id;
    }
}
