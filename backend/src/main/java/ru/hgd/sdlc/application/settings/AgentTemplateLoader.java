package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

@Component
public class AgentTemplateLoader {

    public String agentLaunchCommandKey(String codingAgent) {
        return SettingsService.AGENT_LAUNCH_COMMAND_KEY_PREFIX + normalizeCodingAgent(codingAgent);
    }

    public String agentSettingsJsonEnabledKey(String codingAgent) {
        return SettingsService.AGENT_SETTINGS_JSON_ENABLED_KEY_PREFIX + normalizeCodingAgent(codingAgent);
    }

    public String agentSettingsJsonKey(String codingAgent) {
        return SettingsService.AGENT_SETTINGS_JSON_KEY_PREFIX + normalizeCodingAgent(codingAgent);
    }

    public String agentInitCommandKey(String codingAgent) {
        return SettingsService.AGENT_INIT_COMMAND_KEY_PREFIX + normalizeCodingAgent(codingAgent);
    }

    public String agentRulesPolicyKey(String codingAgent) {
        return SettingsService.AGENT_RULES_POLICY_KEY_PREFIX + normalizeCodingAgent(codingAgent);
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
            return "claude --model {{MODEL}} --dangerously-skip-permissions --output-format stream-json --verbose -p {{PROMPT}}";
        }
        if ("gigacode".equals(normalized)) {
            return "gigacode --model {{MODEL}} -p {{PROMPT}} --approval-mode auto-edit --output-format stream-json --include-partial-messages";
        }
        if ("codex".equals(normalized)) {
            return "CODEX_MODEL={{MODEL}} codex exec --yolo --json {{PROMPT}}";
        }
        if ("opencode".equals(normalized)) {
            // Флаги сверены с opencode CLI 1.17.9: позиционный message, -m provider/model,
            // --format json (структурный вывод под парсеры), --dangerously-skip-permissions (non-interactive).
            return "opencode run --model {{MODEL}} --format json --dangerously-skip-permissions {{PROMPT}}";
        }
        return "qwen --model {{MODEL}} --approval-mode yolo --channel CI --output-format stream-json --include-partial-messages {{PROMPT}}";
    }

    public String defaultAgentInitCommand(String codingAgent) {
        String normalized = normalizeCodingAgent(codingAgent);
        if ("claude".equals(normalized)) {
            return "claude -p \"/init\" --permission-mode acceptEdits";
        }
        if ("gigacode".equals(normalized)) {
            return "gigacode -p \"/init\" --approval-mode auto-edit";
        }
        if ("codex".equals(normalized)) {
            return "codex --yolo \"/init\"";
        }
        if ("opencode".equals(normalized)) {
            // TODO(OC-1): сверить с CLI; команда переопределяема через Settings.
            return "opencode run \"/init\"";
        }
        return "qwen -p \"/init\" --approval-mode yolo";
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
