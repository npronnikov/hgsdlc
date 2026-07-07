package ru.hgd.sdlc.application.execution;

import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class ExecutionTraceBuilder {
    public Map<String, Object> promptPackageBuiltPayload(
            String flowCanonicalName,
            NodeModel node,
            int attemptNo,
            AgentPromptBuilder.AgentPromptPackage promptPackage,
            List<Map<String, Object>> resolvedContext,
            FlowModel flowModel,
            String promptPath,
            String rulesPath,
            String skillsRoot
    ) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("flow_canonical_name", flowCanonicalName);
        payload.put("node_id", node.getId());
        payload.put("attempt_no", attemptNo);
        payload.put("is_start_node", promptPackage.agentInput().startNode());
        payload.put("prompt_checksum", promptPackage.promptChecksum());
        payload.put("agent_input", promptPackage.agentInput());
        payload.put("rendered_prompt", promptPackage.prompt());
        payload.put("resolved_context", resolvedContext);
        payload.put("rule_refs", flowModel.getRuleRefs() == null ? List.of() : flowModel.getRuleRefs());
        payload.put("skill_refs", node.getSkillRefs() == null ? List.of() : node.getSkillRefs());
        if (node.getSubagentRefs() != null && !node.getSubagentRefs().isEmpty()) {
            payload.put("subagent_refs", node.getSubagentRefs());
        }
        payload.put("runtime_files", Map.of(
                "prompt_path", promptPath,
                "rules_path", rulesPath,
                "skills_root", skillsRoot
        ));
        return payload;
    }

    public Map<String, Object> agentInvocationStartedPayload(
            NodeModel node,
            String promptChecksum,
            String workingDirectory,
            List<String> command,
            String sessionMode,
            String sessionId,
            String resumeStrategy,
            String sessionLookup
    ) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("node_id", node.getId());
        payload.put("prompt_checksum", promptChecksum);
        payload.put("working_directory", workingDirectory);
        payload.put("command", command);
        payload.put("session_mode", sessionMode);
        payload.put("session_id", sessionId);
        payload.put("resume_strategy", resumeStrategy);
        payload.put("session_lookup", sessionLookup);
        String nodeModel = node.getModel() == null || node.getModel().trim().isEmpty()
                ? "default"
                : node.getModel();
        payload.put("node_model", nodeModel);
        return payload;
    }

    public Map<String, Object> agentInvocationFinishedPayload(
            NodeModel node,
            String promptChecksum,
            CommandResult agentResult
    ) {
        return Map.of(
                "node_id", node.getId(),
                "prompt_checksum", promptChecksum,
                "status", "ok",
                "exit_code", agentResult.exitCode(),
                "stdout_path", agentResult.stdoutPath(),
                "stderr_path", agentResult.stderrPath(),
                "stdout", TextUtil.truncate(agentResult.stdout(), 12000),
                "stderr", TextUtil.truncate(agentResult.stderr(), 12000)
        );
    }
}
