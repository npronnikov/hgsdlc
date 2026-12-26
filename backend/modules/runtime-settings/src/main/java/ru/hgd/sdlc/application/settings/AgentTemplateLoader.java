package ru.hgd.sdlc.application.settings;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.domain.shared.ValidationException;

@Component
public class AgentTemplateLoader {
    public static final String AGENT_LAUNCH_COMMAND_KEY_PREFIX = "runtime.agent_launch_command.";

    public String agentLaunchCommandKey(String codingAgent) {
        return AGENT_LAUNCH_COMMAND_KEY_PREFIX + normalizeCodingAgent(codingAgent);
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
        return "qwen --acp";
    }

    private String normalizeCodingAgent(String codingAgent) {
        if (codingAgent == null || codingAgent.isBlank()) {
            throw new ValidationException("coding_agent is required");
        }
        return codingAgent.trim().toLowerCase().replace('-', '_');
    }
}
