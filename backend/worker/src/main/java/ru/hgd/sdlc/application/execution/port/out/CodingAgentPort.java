package ru.hgd.sdlc.application.execution.port.out;

import ru.hgd.sdlc.application.execution.*;
import ru.hgd.sdlc.application.execution.exception.*;

import lombok.RequiredArgsConstructor;
import ru.hgd.sdlc.application.catalog.skill.port.in.SkillVersionQueries;
import ru.hgd.sdlc.application.execution.support.AgentRulesFile;
import ru.hgd.sdlc.application.execution.support.AiClarificationPolicy;
import ru.hgd.sdlc.application.catalog.subagent.port.in.SubagentVersionQueries;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.application.execution.support.SubagentFileTarget;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.catalog.skill.SkillFileEntity;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

@RequiredArgsConstructor
public abstract class CodingAgentPort {
    private final SkillVersionQueries skillRepository;
    private final SubagentVersionQueries subagentRepository;
    private final AuditTxService auditTxService;
    private final AgentPromptBuilder agentPromptBuilder;
    private final CatalogContentResolver catalogContentResolver;
    private final WorkspacePort workspacePort;

    @org.springframework.beans.factory.annotation.Autowired
    private RunSkillMaterializerPort runSkillMaterializer;

    public abstract String codingAgent();

    /**
     * Markdown file the agent CLI actually reads its rules from. Defaults to
     * {@code <AGENT>.md}; agents whose CLI uses a different convention (Codex reads
     * {@code AGENTS.md}, never {@code CODEX.md}) must override.
     */
    public String rulesFileName() {
        return AgentRulesFile.forAgent(codingAgent());
    }

    public record MaterializationRequest(
        RunEntity run,
        FlowModel flowModel,
        NodeModel node,
        NodeExecutionEntity execution,
        List<Map<String, Object>> resolvedContext,
        Path projectRoot,
        Path workingRoot,
        Path nodeExecutionRoot,
        List<AgentPromptBuilder.WorkflowProgressEntry> workflowProgress,
        String model,
        boolean clarificationAvailable,
        boolean owned
    ) {
        public MaterializationRequest(
                RunEntity run, FlowModel flowModel, NodeModel node, NodeExecutionEntity execution,
                List<Map<String, Object>> resolvedContext, Path projectRoot, Path workingRoot,
                Path nodeExecutionRoot, List<AgentPromptBuilder.WorkflowProgressEntry> workflowProgress, String model
        ) {
            this(run, flowModel, node, execution, resolvedContext, projectRoot, workingRoot, nodeExecutionRoot,
                    workflowProgress, model, AiClarificationPolicy.isAvailable(run, node), false);
        }

        public MaterializationRequest(
                RunEntity run, FlowModel flowModel, NodeModel node, NodeExecutionEntity execution,
                List<Map<String, Object>> resolvedContext, Path projectRoot, Path workingRoot,
                Path nodeExecutionRoot, List<AgentPromptBuilder.WorkflowProgressEntry> workflowProgress, String model,
                boolean clarificationAvailable
        ) {
            this(run, flowModel, node, execution, resolvedContext, projectRoot, workingRoot, nodeExecutionRoot,
                    workflowProgress, model, clarificationAvailable, false);
        }
    }

    public AgentInvocationContext materializeWorkspace(MaterializationRequest request) throws CodingAgentException {
        RunEntity run = request.run();
        FlowModel flowModel = request.flowModel();
        NodeModel node = request.node();
        Path workingRoot = request.workingRoot();
        Path nodeExecutionRoot = request.nodeExecutionRoot();

        Path root = workingRoot.resolve("." + codingAgent());
        Path skillsRoot = root.resolve("skills");
        Path agentsRoot = root.resolve(SubagentFileTarget.directoryFor(codingAgent()));
        Path promptPath = nodeExecutionRoot.resolve("prompt.md");
        Path stdoutPath = nodeExecutionRoot.resolve("agent.stdout.log");
        Path stderrPath = nodeExecutionRoot.resolve("agent.stderr.log");

        if (request.owned()) {
            requireNoSymlink(root);
            requireNoSymlink(skillsRoot);
            requireNoSymlink(agentsRoot);
        }
        createDirectoriesOrThrow(root);
        createDirectoriesOrThrow(skillsRoot);
        deleteDirectoryContents(skillsRoot);
        if (runSkillMaterializer != null) {
            runSkillMaterializer.materializeRunSkills(skillsRoot);
        }

        CatalogExecutionSnapshots.Snapshot snapshot;
        try {
            snapshot = catalogContentResolver.readRunSnapshot(run);
        } catch (ValidationException ex) {
            throw new CodingAgentException("CATALOG_SNAPSHOT_INVALID", ex.getMessage());
        }
        List<SkillVersion> skills = resolveNodeSkills(flowModel, node, snapshot);
        List<SubagentVersion> subagents = resolveNodeSubagents(flowModel, node, snapshot);

        for (SkillVersion skill : skills) {
            List<SkillFileEntity> files = snapshot == null ? skillRepository.findBySkillVersionIdOrderByPathAsc(skill.getId())
                    : snapshot.skill(skill.getCanonicalName()).files();
            if (request.owned() || snapshot != null) {
                requireChildName(skill.getCanonicalName());
                try {
                    catalogContentResolver.verifyRuntimeSkillPackage(skill, files);
                } catch (ValidationException ex) {
                    throw new CodingAgentException("SKILL_PACKAGE_INVALID", ex.getMessage());
                }
            }
            Path skillDir = skillsRoot.resolve(skill.getCanonicalName());
            if (request.owned()) {
                requireNoSymlink(skillDir);
            }
            createDirectoriesOrThrow(skillDir);
            if (files.isEmpty()) {
                Path skillFile = skillDir.resolve("SKILL.md");
                writeFileOrThrow(skillFile, catalogContentResolver.resolveSkillMarkdown(skill).getBytes(StandardCharsets.UTF_8));
                continue;
            }
            for (SkillFileEntity file : files) {
                Path filePath = skillDir.resolve(file.getPath()).normalize();
                if (!filePath.startsWith(skillDir)) {
                    throw new CodingAgentException("SKILL_PACKAGE_PATH_INVALID", "Skill file path escapes package root: " + file.getPath());
                }
                createDirectoriesOrThrow(filePath.getParent());
                writeFileOrThrow(filePath, file.getTextContent().getBytes(StandardCharsets.UTF_8));
                if (file.isExecutable()) {
                    setExecutable(filePath, request.owned());
                }
            }
        }
        auditTxService.appendAudit(
            run.getId(),
            request.execution().getId(),
            null,
            "skills_materialized",
            ActorType.SYSTEM,
            "runtime",
            Map.of(
                "skills_root", skillsRoot.toString(),
                "skill_refs", node.getSkillRefs() == null ? List.of() : node.getSkillRefs()
            )
        );

        if (!subagents.isEmpty()) {
            createDirectoriesOrThrow(agentsRoot);
            deleteDirectoryContents(agentsRoot);
            Map<String, String> selectedSubagents = new HashMap<>();
            for (SubagentVersion subagent : subagents) {
                String fileName = SubagentFileTarget.fileNameFor(codingAgent(), subagent.getSubagentId());
                if (request.owned()) {
                    requireChildName(fileName);
                    String selected = selectedSubagents.putIfAbsent(fileName, subagent.getCanonicalName());
                    if (selected != null && !selected.equals(subagent.getCanonicalName())) {
                        throw new CodingAgentException("SUBAGENT_FILE_PATH_INVALID",
                                "Subagent versions share a target file: " + selected + ", " + subagent.getCanonicalName());
                    }
                }
                Path subagentFile = agentsRoot.resolve(fileName).normalize();
                if (!subagentFile.startsWith(agentsRoot)) {
                    throw new CodingAgentException("SUBAGENT_FILE_PATH_INVALID", "Subagent file path escapes agents root: " + fileName);
                }
                String definition;
                if (request.owned() || snapshot != null) {
                    try {
                        definition = catalogContentResolver.resolveRuntimeSubagentDefinition(subagent);
                    } catch (ValidationException ex) {
                        throw new CodingAgentException("SUBAGENT_DEFINITION_INVALID", ex.getMessage());
                    }
                } else {
                    definition = catalogContentResolver.resolveSubagentDefinition(subagent);
                }
                writeFileOrThrow(subagentFile, definition.getBytes(StandardCharsets.UTF_8));
            }
            auditTxService.appendAudit(
                run.getId(),
                request.execution().getId(),
                null,
                "subagents_materialized",
                ActorType.SYSTEM,
                "runtime",
                Map.of(
                    "agents_root", agentsRoot.toString(),
                    "subagent_refs", node.getSubagentRefs() == null ? List.of() : node.getSubagentRefs()
                )
            );
        }

        AgentPromptBuilder.AgentPromptPackage promptPackage = request.clarificationAvailable()
                ? agentPromptBuilder.build(run, flowModel, node, request.execution(),
                        request.resolvedContext(), request.workflowProgress(), true)
                : agentPromptBuilder.build(run, flowModel, node, request.execution(),
                        request.resolvedContext(), request.workflowProgress());
        writeFileOrThrow(promptPath, promptPackage.prompt().getBytes(StandardCharsets.UTF_8));

        return new AgentInvocationContext(
            workingRoot,
            promptPath,
            skillsRoot,
            stdoutPath,
            stderrPath,
            promptPackage
        );
    }

    private List<SkillVersion> resolveNodeSkills(FlowModel flowModel, NodeModel node,
            CatalogExecutionSnapshots.Snapshot snapshot) throws CodingAgentException {
        String codingAgent = TextUtil.normalize(flowModel.getCodingAgent());
        List<String> refs = node.getSkillRefs() == null ? List.of() : node.getSkillRefs();
        List<SkillVersion> skills = new ArrayList<>();
        for (String ref : refs) {
            if (ref == null || ref.isBlank()) {
                continue;
            }
            SkillVersion skill;
            try {
                skill = snapshot != null ? snapshot.skill(ref).version() : skillRepository.findFirstByCanonicalName(ref)
                        .orElseThrow(() -> new CodingAgentException("SKILL_NOT_FOUND", "Skill not found: " + ref));
            } catch (ValidationException ex) {
                throw new CodingAgentException("SKILL_NOT_FOUND", ex.getMessage());
            }
            if (!codingAgent.equals(TextUtil.normalize(skill.getCodingAgent().name()))) {
                throw new CodingAgentException(
                    "SKILL_PROVIDER_MISMATCH",
                    "Skill provider must match flow coding_agent " + codingAgent + ": " + ref
                );
            }
            skills.add(skill);
        }
        return skills;
    }

    private List<SubagentVersion> resolveNodeSubagents(FlowModel flowModel, NodeModel node,
            CatalogExecutionSnapshots.Snapshot snapshot) throws CodingAgentException {
        String codingAgent = TextUtil.normalize(flowModel.getCodingAgent());
        List<String> refs = node.getSubagentRefs() == null ? List.of() : node.getSubagentRefs();
        List<SubagentVersion> subagents = new ArrayList<>();
        for (String ref : refs) {
            if (ref == null || ref.isBlank()) {
                continue;
            }
            SubagentVersion subagent;
            try {
                subagent = snapshot != null ? snapshot.subagent(ref) : subagentRepository.findFirstByCanonicalName(ref)
                        .orElseThrow(() -> new CodingAgentException("SUBAGENT_NOT_FOUND", "Subagent not found: " + ref));
            } catch (ValidationException ex) {
                throw new CodingAgentException("SUBAGENT_NOT_FOUND", ex.getMessage());
            }
            if (!codingAgent.equals(TextUtil.normalize(subagent.getCodingAgent().name()))) {
                throw new CodingAgentException(
                    "SUBAGENT_PROVIDER_MISMATCH",
                    "Subagent provider must match flow coding_agent " + codingAgent + ": " + ref
                );
            }
            subagents.add(subagent);
        }
        return subagents;
    }
    private void createDirectoriesOrThrow(Path directory) throws CodingAgentException {
        if (directory == null) {
            return;
        }
        try {
            workspacePort.createDirectories(directory);
        } catch (IOException ex) {
            throw new CodingAgentException("AGENT_WORKSPACE_FAILED", "Failed to create directory: " + directory);
        }
    }

    private void writeFileOrThrow(Path path, byte[] content) throws CodingAgentException {
        try {
            if (path.getParent() != null) {
                workspacePort.createDirectories(path.getParent());
            }
            workspacePort.write(path, content == null ? new byte[0] : content);
        } catch (IOException ex) {
            throw new CodingAgentException("AGENT_WORKSPACE_FAILED", "Failed to write file: " + path);
        }
    }

    private void requireChildName(String name) throws CodingAgentException {
        if (name == null || name.isBlank() || ".".equals(name) || "..".equals(name)
                || name.contains("/") || name.contains("\\") || name.chars().anyMatch(Character::isISOControl)) {
            throw new CodingAgentException("CATALOG_MATERIAL_PATH_INVALID", "Invalid catalog material name");
        }
    }

    private void requireNoSymlink(Path directory) throws CodingAgentException {
        if (Files.isSymbolicLink(directory)) {
            throw new CodingAgentException("CATALOG_MATERIAL_PATH_INVALID",
                    "Catalog material directory is a symbolic link: " + directory);
        }
    }

    private void setExecutable(Path path, boolean verify) throws CodingAgentException {
        boolean executable;
        try {
            executable = path.toFile().setExecutable(true, true);
        } catch (RuntimeException ex) {
            throw new CodingAgentException("AGENT_WORKSPACE_FAILED", "Failed to set executable bit: " + path);
        }
        if (verify && !executable) {
            throw new CodingAgentException("AGENT_WORKSPACE_FAILED", "Failed to set executable bit: " + path);
        }
    }

    private void deleteDirectoryContents(Path directory) throws CodingAgentException {
        if (directory == null || !workspacePort.exists(directory)) {
            return;
        }
        try {
            for (Path path : workspacePort.listDescendantsReverse(directory)) {
                workspacePort.deleteIfExists(path);
            }
        } catch (IOException ex) {
            throw new CodingAgentException("AGENT_WORKSPACE_FAILED", "Failed to clean directory: " + directory);
        }
    }

}
