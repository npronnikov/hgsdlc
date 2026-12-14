package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

@Component
public class AgentTemplateLoader {
    public static final String AGENT_LAUNCH_COMMAND_KEY_PREFIX = "runtime.agent_launch_command.";
    public static final String AGENT_SETTINGS_JSON_KEY_PREFIX = "runtime.agent_settings_json.";
    public static final String AGENT_SETTINGS_JSON_ENABLED_KEY_PREFIX = "runtime.agent_settings_json_enabled.";

    public String agentLaunchCommandKey(String codingAgent) {
        return AGENT_LAUNCH_COMMAND_KEY_PREFIX + normalizeCodingAgent(codingAgent);
    }

    public String agentSettingsJsonEnabledKey(String codingAgent) {
        return AGENT_SETTINGS_JSON_ENABLED_KEY_PREFIX + normalizeCodingAgent(codingAgent);
    }

    public String agentSettingsJsonKey(String codingAgent) {
        return AGENT_SETTINGS_JSON_KEY_PREFIX + normalizeCodingAgent(codingAgent);
    }

    public String agentSettingsJsonTemplateResourcePath(String codingAgent) {
        if ("claude".equals(codingAgent)) {
            return "runtime/agent-settings-json/claude.settings.json";
        }
        if ("gigacode".equals(codingAgent)) {
            return "runtime/agent-settings-json/gigacode.settings.json";
        }
        if ("codex".equals(codingAgent)) {
            return "runtime/agent-settings-json/codex.settings.json";
        }
        if ("opencode".equals(codingAgent)) {
            return "runtime/agent-settings-json/opencode.settings.json";
        }
        return "runtime/agent-settings-json/qwen.settings.json";
    }

    public String defaultAgentLaunchCommand(String codingAgent) {
        String normalized = normalizeCodingAgent(codingAgent);
        if ("claude".equals(normalized)) {
            return "npx -y @agentclientprotocol/claude-agent-acp";
        }
        if ("gigacode".equals(normalized)) {
            return "gigacode --acp";
        }
        if ("codex".equals(normalized)) {
            return "npx -y @agentclientprotocol/codex-acp";
        }
        if ("opencode".equals(normalized)) {
            return "opencode acp";
        }
        return "qwen --acp";
    }

    public String loadTemplate(String codingAgent) {
        String normalizedAgent = normalizeCodingAgent(codingAgent);
        String resourcePath = agentSettingsJsonTemplateResourcePath(normalizedAgent);
        return loadClasspathResource(resourcePath);
    }

    private String loadClasspathResource(String path) {
        ClassLoader classLoader = AgentTemplateLoader.class.getClassLoader();
        try (InputStream inputStream = classLoader.getResourceAsStream(path)) {
            if (inputStream == null) {
                return "{\n}\n";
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
        return codingAgent.trim().toLowerCase().replace('-', '_');
    }
}
