package ru.hgd.sdlc.application.settings;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.mcp.AgentMcpConfigRenderer;
import ru.hgd.sdlc.application.execution.mcp.McpRunSnapshot;
import ru.hgd.sdlc.domain.project.RepositoryAlias;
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
            skillsPath(Path.of(""), id);
            subagentsPath(Path.of(""), id);
            validateIntegration(id, descriptor);
            privatePaths(id);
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

    private void validateIntegration(String id, CodingAgentCatalogProperties.Descriptor descriptor) {
        var mcp = descriptor.getMcp();
        if (mcp == null || mcp.getFormat() == null || mcp.getCliArgs() == null || mcp.getMergeSections() == null
                || descriptor.getLogFormat() == null || descriptor.getUsageFormat() == null
                || descriptor.getUsageFormat() == CodingAgentCatalogProperties.EventFormat.ACP) {
            throw new ValidationException("Invalid integration format for " + id);
        }
        if (mcp.getFormat() != CodingAgentCatalogProperties.McpFormat.NONE) {
            mcpPath(id);
        }
        if (!mcp.getMergeSections().isEmpty()
                && mcp.getFormat() != CodingAgentCatalogProperties.McpFormat.ALLOWED_JSON
                && mcp.getFormat() != CodingAgentCatalogProperties.McpFormat.STRICT_JSON) {
            throw new ValidationException("MCP merge-sections require a JSON format for " + id);
        }
        if (mcp.getCliArgs().stream().anyMatch(java.util.Objects::isNull)
                || mcp.getMergeSections().stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new ValidationException("Invalid MCP arguments or merge sections for " + id);
        }
        var process = descriptor.getProcess();
        if (process == null || process.getEnvironment() == null || process.getInheritFiles() == null) {
            throw new ValidationException("Invalid process configuration for " + id);
        }
        process.getEnvironment().forEach((key, value) -> {
            if (!validEnvironmentName(key) || value == null || value.indexOf('\0') >= 0) {
                throw new ValidationException("Invalid process environment for " + id);
            }
        });
        if (process.getHomeEnv() != null || process.getHomePath() != null
                || process.getInheritedHome() != null || !process.getInheritFiles().isEmpty()) {
            if (!validEnvironmentName(process.getHomeEnv())) {
                throw new ValidationException("process.home-env is required for " + id);
            }
            relativePath(process.getHomePath());
            if (process.getInheritedHome() != null) relativePath(process.getInheritedHome());
            process.getInheritFiles().forEach(this::relativePath);
        }
        var fields = descriptor.getSkillFrontmatter();
        if (fields == null || fields.stream().anyMatch(field -> field == null || field.getField() == null
                || field.getField().isBlank() || field.getMeaning() == null || field.getMeaning().isBlank())
                || fields.stream().map(CodingAgentCatalogProperties.FrontmatterField::getField).distinct().count() != fields.size()) {
            throw new ValidationException("Invalid skill-frontmatter for " + id);
        }
    }

    private boolean validEnvironmentName(String value) {
        return value != null && value.matches("[A-Za-z_][A-Za-z0-9_]*");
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

    public Path skillsPath(Path root, String codingAgent) {
        return layoutPath(root, codingAgent, descriptor(codingAgent).getSkillsPath(), "skills");
    }

    public Path subagentsPath(Path root, String codingAgent) {
        return layoutPath(root, codingAgent, descriptor(codingAgent).getSubagentsPath(), "agents");
    }

    private Path layoutPath(Path root, String id, String configured, String directory) {
        return root.resolve(relativePath(configured == null ? "." + normalizeCodingAgent(id) + "/" + directory : configured));
    }

    public Path mcpPath(String codingAgent) {
        String configured = descriptor(codingAgent).getMcp().getPath();
        return configured == null ? settingsPath(Path.of(""), codingAgent) : relativePath(configured);
    }

    public List<String> privatePaths(String codingAgent) {
        var descriptor = descriptor(codingAgent);
        var paths = new java.util.LinkedHashSet<String>();
        List<String> configured = descriptor.getPrivatePaths();
        for (String value : configured == null ? List.of("." + requireSupported(codingAgent)) : configured) {
            paths.add(relativePath(value).normalize().toString().replace('\\', '/'));
        }
        paths.add(skillsPath(Path.of(""), codingAgent).normalize().toString().replace('\\', '/'));
        paths.add(subagentsPath(Path.of(""), codingAgent).normalize().toString().replace('\\', '/'));
        paths.add(settingsPath(Path.of(""), codingAgent).normalize().toString().replace('\\', '/'));
        if (descriptor.getMcp().getFormat() != CodingAgentCatalogProperties.McpFormat.NONE) {
            paths.add(mcpPath(codingAgent).normalize().toString().replace('\\', '/'));
        }
        if (descriptor.getProcess().getHomePath() != null) {
            paths.add(relativePath(descriptor.getProcess().getHomePath()).normalize().toString().replace('\\', '/'));
        }
        return paths.stream().filter(path -> paths.stream()
                .noneMatch(parent -> !parent.equals(path) && path.startsWith(parent + "/"))).toList();
    }

    public List<String> privatePaths(String codingAgent, Path workspaceRoot, Path scopeRoot) {
        Path root = workspaceRoot.toAbsolutePath().normalize();
        Path scope = scopeRoot.toAbsolutePath().normalize();
        return privatePaths(codingAgent).stream().map(root::resolve).map(Path::normalize)
                .filter(path -> path.startsWith(scope) && !path.equals(scope))
                .map(path -> scope.relativize(path).toString().replace('\\', '/')).toList();
    }

    public java.util.Set<String> reservedRepositoryAliases() {
        var reserved = new java.util.HashSet<>(RepositoryAlias.reservedNames());
        for (String id : supportedAgents()) {
            for (String path : privatePaths(id)) {
                reserved.add(Path.of(path).getName(0).toString().toLowerCase(Locale.ROOT));
            }
            reserved.add(Path.of(rulesFile(id)).getName(0).toString().toLowerCase(Locale.ROOT));
        }
        return java.util.Set.copyOf(reserved);
    }

    public String requireRepositoryAlias(String value) {
        String alias = RepositoryAlias.requireValid(value);
        if (reservedRepositoryAliases().contains(alias.toLowerCase(Locale.ROOT))) {
            throw new ValidationException("repository alias overlaps agent workspace: " + alias);
        }
        return alias;
    }

    public AgentMcpConfigRenderer.RenderRequest mcpRequest(
            String codingAgent, Path projectRoot, Path configRoot,
            java.util.Map<String, McpRunSnapshot.Setting> settings,
            List<String> selectedRefs) {
        Path root = configRoot == null ? projectRoot : configRoot;
        Path path = mcpPath(codingAgent);
        List<String> args = descriptor(codingAgent).getMcp().getCliArgs().stream()
                .map(value -> value.replace("{config_path}", root.resolve(path).toString())).toList();
        return new AgentMcpConfigRenderer.RenderRequest(
                requireSupported(codingAgent), projectRoot, root, settings, selectedRefs, path, args);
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
        if (path.isAbsolute() || value.matches("^[a-zA-Z]:.*") || value.indexOf('\\') >= 0
                || path.normalize().startsWith("..") || path.normalize().toString().isBlank()) {
            throw new ValidationException("Agent file path must stay within workspace: " + value);
        }
        return path.normalize();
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
