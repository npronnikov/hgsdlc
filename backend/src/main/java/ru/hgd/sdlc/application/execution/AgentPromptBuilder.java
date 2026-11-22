package ru.hgd.sdlc.application.execution;

import com.fasterxml.jackson.core.io.JsonStringEncoder;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.application.execution.service.RunUserFileService;
import ru.hgd.sdlc.application.execution.support.AiClarificationPaths;
import ru.hgd.sdlc.application.execution.support.AiClarificationPolicy;
import ru.hgd.sdlc.domain.catalog.workflow.RoutingType;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.domain.shared.util.LogicalPathUtil;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
public class AgentPromptBuilder {
    private static final String SYSTEM_INTRO_SECTION_TOKEN      = "{{SYSTEM_INTRO_SECTION}}";
    private static final String WORKFLOW_PROGRESS_SECTION_TOKEN = "{{WORKFLOW_PROGRESS_SECTION}}";
    private static final String TASK_SECTION_TOKEN              = "{{TASK_SECTION}}";
    private static final String INPUTS_SECTION_TOKEN            = "{{INPUTS_SECTION}}";
    private static final String EXPECTED_OUTPUTS_SECTION_TOKEN  = "{{EXPECTED_OUTPUTS_SECTION}}";
    private static final String CLARIFICATION_SECTION_TOKEN     = "{{CLARIFICATION_SECTION}}";
    private static final String STRUCTURED_OUTPUT_SECTION_TOKEN = "{{STRUCTURED_OUTPUT_SECTION}}";
    private static final String FOOTER_SECTION_TOKEN            = "{{FOOTER_SECTION}}";

    private final String promptTemplate;
    private final Map<String, PromptTexts> promptTextsMap;
    private final SettingsService settingsService;
    private final RunUserFileService runUserFileService;

    public AgentPromptBuilder(
            @Value("classpath:runtime/prompt-template.md") Resource promptTemplateResource,
            @Value("classpath:runtime/prompt-texts.en.yaml") Resource enTextsResource,
            @Value("classpath:runtime/prompt-texts.ru.yaml") Resource ruTextsResource,
            @Lazy SettingsService settingsService,
            RunUserFileService runUserFileService
    ) {
        this.promptTemplate = readTemplate(promptTemplateResource);
        this.promptTextsMap = Map.of(
                "en", readPromptTexts(enTextsResource),
                "ru", readPromptTexts(ruTextsResource)
        );
        this.settingsService = settingsService;
        this.runUserFileService = runUserFileService;
    }

    private PromptTexts resolvePromptTexts() {
        String lang = settingsService.getPromptLanguage();
        return promptTextsMap.getOrDefault(lang, promptTextsMap.get("en"));
    }

    public AgentPromptPackage build(
            RunEntity run,
            FlowModel flowModel,
            NodeModel node,
            NodeExecutionEntity execution,
            List<Map<String, Object>> resolvedContext,
            List<WorkflowProgressEntry> workflowProgress
    ) {
        return build(run, flowModel, node, execution, resolvedContext, workflowProgress,
                AiClarificationPolicy.isAvailable(run, node));
    }

    public AgentPromptPackage build(
            RunEntity run,
            FlowModel flowModel,
            NodeModel node,
            NodeExecutionEntity execution,
            List<Map<String, Object>> resolvedContext,
            List<WorkflowProgressEntry> workflowProgress,
            boolean clarificationAvailable
    ) {
        boolean startNode = isStartNode(flowModel, node);
        String instruction = TextUtil.trimToNull(node.getInstruction());
        String task = instruction;

        PromptTexts texts = resolvePromptTexts();
        List<String> inputs = summarizePromptInputs(run, resolvedContext, texts);
        List<String> outputFiles = summarizeOutputFiles(node, execution);
        List<String> projectChangePaths = summarizeProjectChangePaths(node);
        boolean hasProjectChanges = !projectChangePaths.isEmpty()
                || hasRequiredMutations(node.getExpectedMutations());

        AgentInput agentInput = new AgentInput(
                startNode,
                task,
                inputs,
                outputFiles,
                projectChangePaths,
                hasProjectChanges,
                isDynamicRouting(node),
                workflowProgress == null ? List.of() : workflowProgress,
                summarizeNodeSkills(node),
                summarizeNodeSubagents(node),
                node.getId(),
                execution.getAttemptNo()
        );
        String attemptNodeId = execution.getNodeId() == null ? node.getId() : execution.getNodeId();
        String prompt = renderPrompt(agentInput, texts, attemptNodeId, clarificationAvailable);
        return new AgentPromptPackage(agentInput, prompt, ChecksumUtil.sha256(prompt));
    }

    private String renderPrompt(AgentInput a, PromptTexts texts, String attemptNodeId, boolean clarificationAvailable) {
        String summaryPath = runScopeArtifactPath(attemptNodeId, a.attemptNo(), "step-summary.json");
        String rendered = promptTemplate
                .replace(CLARIFICATION_SECTION_TOKEN,    clarificationAvailable
                        ? buildClarificationSection(a, texts, summaryPath, attemptNodeId) : "")
                .replace(SYSTEM_INTRO_SECTION_TOKEN,      buildSystemIntroSection(texts, clarificationAvailable))
                .replace(WORKFLOW_PROGRESS_SECTION_TOKEN, buildWorkflowProgressSection(a.workflowProgress(), a.stepId(), a.attemptNo(), texts))
                .replace(TASK_SECTION_TOKEN,              buildTaskSection(a.task(), texts))
                .replace(INPUTS_SECTION_TOKEN,            buildInputsSection(a.inputs(), texts))
                .replace(EXPECTED_OUTPUTS_SECTION_TOKEN,  buildExpectedOutputsSection(a.outputFiles(), a.projectChangePaths(), a.hasProjectChanges(), texts))
                .replace(STRUCTURED_OUTPUT_SECTION_TOKEN, buildStructuredOutputSection(
                        a.stepId(), a.attemptNo(), a.dynamicRouting(), summaryPath, texts))
                .replace(FOOTER_SECTION_TOKEN,            buildFooterSection(a.skills(), a.subagents(), texts));
        return normalizePrompt(rendered);
    }

    private String buildSystemIntroSection(PromptTexts texts, boolean clarificationAvailable) {
        return texts.systemRulesBegin() + "\n"
                + texts.systemIntro().replace("{missing_data_rule}",
                        clarificationAvailable ? texts.clarificationRule() : texts.missingDataRule()).stripTrailing() + "\n"
                + texts.systemRulesEnd() + "\n\n";
    }

    private String buildWorkflowProgressSection(
            List<WorkflowProgressEntry> progress, String currentStepId, int currentAttemptNo, PromptTexts texts) {
        if (progress == null || progress.isEmpty()) {
            return "";
        }
        int totalStepNo = progress.size() + 1;
        StringBuilder sb = new StringBuilder();
        sb.append(texts.workflowProgressHeader()
                .replace("{step_no}", String.valueOf(totalStepNo))
                .replace("{step_id}", currentStepId != null ? currentStepId : ""))
                .append("\n");
        for (WorkflowProgressEntry entry : progress) {
            sb.append(texts.workflowProgressStep()
                    .replace("{step_no}", String.valueOf(entry.stepNo()))
                    .replace("{step_id}", entry.stepId() != null ? entry.stepId() : "")
                    .replace("{summary}", entry.summary() != null ? entry.summary() : ""))
                    .append("\n");
        }
        sb.append("\n");
        return sb.toString();
    }

    private String buildTaskSection(String task, PromptTexts texts) {
        if (task == null) {
            return "";
        }
        String normalizedTask = normalizeTaskInstruction(task);
        if (normalizedTask == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(texts.taskHeader()).append("\n");
        sb.append(normalizedTask).append("\n");
        sb.append("\n");
        return sb.toString();
    }

    private String buildInputsSection(List<String> inputs, PromptTexts texts) {
        if (inputs.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(texts.inputsHeader()).append("\n");
        for (String input : inputs) {
            sb.append("- ").append(input).append("\n");
        }
        sb.append("\n");
        return sb.toString();
    }

    private String buildExpectedOutputsSection(
            List<String> outputFiles, List<String> projectChangePaths, boolean hasProjectChanges, PromptTexts texts) {
        if (outputFiles.isEmpty() && !hasProjectChanges) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        if (!outputFiles.isEmpty()) {
            sb.append(texts.outputFilesHeader()).append("\n");
            for (String path : outputFiles) {
                sb.append("- ").append(path).append("\n");
            }
            if (hasProjectChanges) {
                sb.append("\n");
            }
        }
        if (hasProjectChanges) {
            sb.append(texts.projectChangesHeader()).append("\n");
            if (!projectChangePaths.isEmpty()) {
                for (String path : projectChangePaths) {
                    sb.append("- ").append(path).append("\n");
                }
            }
        }
        sb.append("\n");
        return sb.toString();
    }

    private String buildStructuredOutputSection(
            String stepId, int attemptNo, boolean dynamicRouting, String summaryPath, PromptTexts texts) {
        String routeJsonLine = dynamicRouting
                ? ",\n  \"route\": \"user_defined_route\""
                : "";
        return texts.structuredOutput()
                .replace("{step_id}", jsonStringContents(stepId))
                .replace("{attempt_no}", String.valueOf(attemptNo))
                .replace("{step_summary_path}", summaryPath)
                .replace("{route_json_line}", routeJsonLine)
                .stripTrailing() + "\n\n";
    }

    private String buildClarificationSection(AgentInput input, PromptTexts texts, String summaryPath, String attemptNodeId) {
        return texts.clarification()
                .replace("{clarification_form_path}", runScopeArtifactPath(attemptNodeId, input.attemptNo(), AiClarificationPaths.FORM_PATH))
                .replace("{form_path}", AiClarificationPaths.FORM_PATH)
                .replace("{step_summary_path}", summaryPath)
                .replace("{step_id}", jsonStringContents(input.stepId()))
                .replace("{attempt_no}", String.valueOf(input.attemptNo()))
                .stripTrailing() + "\n\n";
    }

    private String jsonStringContents(String value) {
        return value == null ? "" : new String(JsonStringEncoder.getInstance().quoteAsString(value));
    }

    private String buildFooterSection(List<String> skills, List<String> subagents, PromptTexts texts) {
        boolean hasSkills = skills != null && !skills.isEmpty();
        boolean hasSubagents = subagents != null && !subagents.isEmpty();
        if (!hasSkills && !hasSubagents) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        if (hasSkills) {
            sb.append(texts.skillsListHeader()).append("\n");
            for (String skill : skills) {
                sb.append("- ").append(skill).append("\n");
            }
            if (hasSubagents) {
                sb.append("\n");
            }
        }
        if (hasSubagents) {
            sb.append(texts.subagentsListHeader()).append("\n");
            for (String subagent : subagents) {
                sb.append("- ").append(subagent).append("\n");
            }
        }
        sb.append("\n");
        return sb.toString();
    }

    private String normalizePrompt(String prompt) {
        String normalized = prompt.replace("\r\n", "\n");
        return normalized.replaceAll("\n{3,}", "\n\n");
    }

    private String readTemplate(Resource templateResource) {
        try (InputStream inputStream = templateResource.getInputStream()) {
            return new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to load runtime prompt template", exception);
        }
    }

    private PromptTexts readPromptTexts(Resource promptTextsResource) {
        ObjectMapper mapper = new ObjectMapper(new YAMLFactory());
        try (InputStream inputStream = promptTextsResource.getInputStream()) {
            JsonNode root = mapper.readTree(inputStream);
            return new PromptTexts(
                    text(root, "/sections/system_intro"),
                    text(root, "/sections/workflow_progress_header"),
                    text(root, "/sections/workflow_progress_step"),
                    text(root, "/sections/task_header"),
                    text(root, "/sections/system_rules_begin"),
                    text(root, "/sections/system_rules_end"),
                    text(root, "/sections/inputs_header"),
                    text(root, "/sections/output_files_header"),
                    text(root, "/sections/project_changes_header"),
                    text(root, "/sections/missing_data_rule"),
                    text(root, "/sections/clarification_rule"),
                    text(root, "/sections/clarification"),
                    text(root, "/sections/structured_output"),
                    text(root, "/sections/skills_list_header"),
                    text(root, "/sections/subagents_list_header"),
                    text(root, "/inputs/use_upstream_artifact_by_path"),
                    text(root, "/inputs/use_upstream_artifact_by_key_and_path"),
                    text(root, "/inputs/use_upstream_artifact_by_value"),
                    text(root, "/inputs/use_user_file_by_value"),
                    text(root, "/inputs/use_user_file_truncated"),
                    text(root, "/inputs/use_user_file_by_path")
            );
        } catch (IOException exception) {
            throw new IllegalStateException("Failed to load runtime prompt texts", exception);
        }
    }

    private String text(JsonNode root, String jsonPointer) {
        JsonNode node = root.at(jsonPointer);
        if (node.isMissingNode() || node.isNull()) {
            throw new IllegalStateException("Missing prompt text: " + jsonPointer);
        }
        String value = TextUtil.trimToNull(node.asText());
        if (value == null) {
            throw new IllegalStateException("Blank prompt text: " + jsonPointer);
        }
        return value;
    }

    private List<String> summarizePromptInputs(RunEntity run, List<Map<String, Object>> resolvedContext, PromptTexts texts) {
        List<String> inputs = new ArrayList<>();
        for (Map<String, Object> contextEntry : resolvedContext) {
            String type = TextUtil.normalize(asString(contextEntry.get("type")));
            switch (type) {
                case "artifact_ref" -> {
                    String artifactKey = TextUtil.trimToNull(asString(contextEntry.get("artifact_key")));
                    String path = normalizePromptInputPath(TextUtil.trimToNull(asString(contextEntry.get("path"))), run);
                    String transferMode = TextUtil.normalize(asString(contextEntry.get("transfer_mode")));
                    if ("by_value".equals(transferMode)) {
                        String content = TextUtil.trimToNull(asString(contextEntry.get("content")));
                        String sizeBytes = String.valueOf(asLong(contextEntry.get("size_bytes")));
                        long sizeTokensApprox = asLong(contextEntry.get("size_tokens_approx"));
                        if (sizeTokensApprox <= 0) {
                            long bytes = asLong(contextEntry.get("size_bytes"));
                            sizeTokensApprox = bytes <= 0 ? 0 : Math.max(1, Math.round((double) bytes / 4));
                        }
                        inputs.add(texts.useUpstreamArtifactByValue()
                                .replace("{artifact_key}", artifactKey == null ? "artifact" : artifactKey)
                                .replace("{path}", path == null ? "path is not provided" : path)
                                .replace("{size_tokens_approx}", String.valueOf(sizeTokensApprox))
                                .replace("{size_bytes}", sizeBytes)
                                .replace("{content}", content == null ? "" : content));
                    } else {
                        inputs.add(artifactKey == null
                                ? texts.useUpstreamArtifactByPath()
                                        .replace("{path}", path == null ? "path is not provided" : path)
                                : texts.useUpstreamArtifactByKeyAndPath()
                                        .replace("{artifact_key}", artifactKey)
                                        .replace("{path}", path == null ? "path is not provided" : path));
                    }
                }
                default -> {
                }
            }
        }
        for (RunUserFileService.UserFilePromptEntry entry : runUserFileService.resolvePromptEntries(run)) {
            inputs.add(userFileInputLine(entry, texts));
        }
        return inputs.stream().distinct().toList();
    }

    private String userFileInputLine(RunUserFileService.UserFilePromptEntry entry, PromptTexts texts) {
        if (entry.content() == null) {
            return substitute(texts.useUserFileByPath(), Map.of(
                    "{name}", entry.name(),
                    "{path}", entry.path()));
        }
        String fence = "`".repeat(Math.max(3, longestBacktickRun(entry.content()) + 1));
        String line = substitute(texts.useUserFileByValue(), Map.of(
                        "{name}", entry.name(),
                        "{size_bytes}", String.valueOf(entry.sizeBytes())))
                + "\n" + fence + "text\n" + entry.content() + "\n" + fence;
        if (entry.truncated()) {
            line += "\n" + substitute(texts.useUserFileTruncated(), Map.of(
                    "{shown_chars}", String.valueOf(entry.content().length()),
                    "{size_bytes}", String.valueOf(entry.sizeBytes()),
                    "{path}", entry.path()));
        }
        return line;
    }

    // single pass: substituted values are never rescanned, so literal placeholder tokens inside them survive
    private static String substitute(String template, Map<String, String> values) {
        StringBuilder result = new StringBuilder(template.length());
        int position = 0;
        while (position < template.length()) {
            int open = template.indexOf('{', position);
            if (open < 0) {
                result.append(template, position, template.length());
                break;
            }
            int close = template.indexOf('}', open);
            if (close < 0) {
                result.append(template, position, template.length());
                break;
            }
            String value = values.get(template.substring(open, close + 1));
            if (value == null) {
                result.append(template, position, close + 1);
            } else {
                result.append(template, position, open).append(value);
            }
            position = close + 1;
        }
        return result.toString();
    }

    // the inline fence must be longer than any backtick run in the content, or the content could close it
    private static int longestBacktickRun(String text) {
        int longest = 0;
        int current = 0;
        for (int index = 0; index < text.length(); index++) {
            current = text.charAt(index) == '`' ? current + 1 : 0;
            longest = Math.max(longest, current);
        }
        return longest;
    }

    private String normalizePromptInputPath(String path, RunEntity run) {
        if (path == null) {
            return null;
        }
        String normalized = path.replace('\\', '/');
        String workspaceRootRaw = run == null ? null : TextUtil.trimToNull(run.getWorkspaceRoot());
        if (workspaceRootRaw != null) {
            String normalizedWorkspaceRoot = workspaceRootRaw.replace('\\', '/');
            if (normalized.equals(normalizedWorkspaceRoot)) {
                return ".";
            }
            String workspacePrefix = normalizedWorkspaceRoot.endsWith("/")
                    ? normalizedWorkspaceRoot
                    : normalizedWorkspaceRoot + "/";
            if (normalized.startsWith(workspacePrefix)) {
                String relative = normalized.substring(workspacePrefix.length());
                if (!relative.isBlank() && !LogicalPathUtil.escapesRelativeRoot(relative)) {
                    return LogicalPathUtil.normalizeRelative(relative);
                }
            }
        }
        int runScopeIndex = normalized.indexOf("/.hgsdlc/");
        if (runScopeIndex >= 0) {
            return normalized.substring(runScopeIndex + 1);
        }
        if (normalized.endsWith("/.hgsdlc")) {
            return ".hgsdlc";
        }
        try {
            Path inputPath = Path.of(path);
            if (!inputPath.isAbsolute()) {
                return normalized;
            }
            if (workspaceRootRaw != null) {
                Path workspaceRoot = Path.of(workspaceRootRaw).toAbsolutePath().normalize();
                Path absoluteInputPath = inputPath.toAbsolutePath().normalize();
                if (absoluteInputPath.startsWith(workspaceRoot)) {
                    String relative = workspaceRoot.relativize(absoluteInputPath).toString().replace('\\', '/');
                    if (!relative.isBlank()) {
                        return relative;
                    }
                }
            }
        } catch (Exception ignored) {
            // Keep the original path representation if normalization fails.
        }
        if (LogicalPathUtil.isAbsolutePathLike(normalized) && normalized.contains("/.hgsdlc/")) {
            return normalized.substring(normalized.indexOf("/.hgsdlc/") + 1);
        }
        return normalized;
    }

    private List<String> summarizeOutputFiles(NodeModel node, NodeExecutionEntity execution) {
        List<String> outputFiles = new ArrayList<>();
        List<PathRequirement> producedArtifacts = node.getProducedArtifacts() == null
                ? List.of() : node.getProducedArtifacts();
        for (PathRequirement requirement : producedArtifacts) {
            if (requirement == null || !Boolean.TRUE.equals(requirement.getRequired())) {
                continue;
            }
            String path = TextUtil.trimToNull(requirement.getPath());
            if (path != null && !"project".equals(TextUtil.normalize(requirement.getScope()))) {
                outputFiles.add(runScopeArtifactPath(node.getId(), execution.getAttemptNo(), path));
            }
        }
        return outputFiles.stream().distinct().toList();
    }

    private List<String> summarizeProjectChangePaths(NodeModel node) {
        List<String> paths = new ArrayList<>();
        List<PathRequirement> producedArtifacts = node.getProducedArtifacts() == null
                ? List.of() : node.getProducedArtifacts();
        for (PathRequirement artifact : producedArtifacts) {
            if (artifact == null || !Boolean.TRUE.equals(artifact.getRequired())) {
                continue;
            }
            if ("project".equals(TextUtil.normalize(artifact.getScope()))) {
                String path = TextUtil.trimToNull(artifact.getPath());
                if (path != null) {
                    paths.add(path);
                }
            }
        }
        List<PathRequirement> mutations = node.getExpectedMutations();
        if (mutations != null) {
            for (PathRequirement mutation : mutations) {
                if (mutation == null || !Boolean.TRUE.equals(mutation.getRequired())) {
                    continue;
                }
                String path = TextUtil.trimToNull(mutation.getPath());
                if (path != null) {
                    paths.add(path);
                }
            }
        }
        return paths.stream().distinct().toList();
    }

    private List<String> summarizeNodeSkills(NodeModel node) {
        if (node == null || node.getSkillRefs() == null) {
            return List.of();
        }
        return node.getSkillRefs().stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .distinct()
                .toList();
    }

    private List<String> summarizeNodeSubagents(NodeModel node) {
        if (node == null || node.getSubagentRefs() == null) {
            return List.of();
        }
        return node.getSubagentRefs().stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .distinct()
                .toList();
    }

    private boolean hasRequiredMutations(List<PathRequirement> mutations) {
        if (mutations == null) {
            return false;
        }
        for (PathRequirement mutation : mutations) {
            if (mutation != null && Boolean.TRUE.equals(mutation.getRequired())) {
                return true;
            }
        }
        return false;
    }

    private String runScopeArtifactPath(String stepId, int attemptNo, String artifactPath) {
        String normalized = artifactPath.replace('\\', '/');
        return ".hgsdlc/nodes/" + (stepId == null || stepId.isBlank() ? "node" : stepId)
                + "/attempt-" + attemptNo + "/" + normalized;
    }

    private boolean isStartNode(FlowModel flowModel, NodeModel node) {
        return flowModel != null
                && node != null
                && flowModel.getStartNodeId() != null
                && flowModel.getStartNodeId().equals(node.getId());
    }

    private boolean isDynamicRouting(NodeModel node) {
        if (node == null) {
            return false;
        }
        String routingType = TextUtil.normalize(TextUtil.trimToNull(node.getRoutingType()));
        return RoutingType.DYNAMIC.equals(routingType);
    }

    private String normalizeTaskInstruction(String task) {
        if (task == null) {
            return null;
        }
        List<String> filtered = task.lines()
                .filter((line) -> {
                    String trimmed = line == null ? null : line.trim();
                    if (trimmed == null || trimmed.isEmpty()) {
                        return true;
                    }
                    return !"Строго следуй подключенному skill.".equals(trimmed)
                            && !"Strictly follow the attached skill.".equals(trimmed);
                })
                .toList();
        String normalized = String.join("\n", filtered).trim();
        return normalized.isEmpty() ? null : normalized;
    }

    private String asString(Object value) {
        return value instanceof String stringValue ? stringValue : null;
    }

    private long asLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        return 0L;
    }

    public record AgentPromptPackage(
            AgentInput agentInput,
            String prompt,
            String promptChecksum
    ) {}

    public record AgentInput(
            boolean startNode,
            String task,
            List<String> inputs,
            List<String> outputFiles,
            List<String> projectChangePaths,
            boolean hasProjectChanges,
            boolean dynamicRouting,
            List<WorkflowProgressEntry> workflowProgress,
            List<String> skills,
            List<String> subagents,
            String stepId,
            int attemptNo
    ) {}

    public record WorkflowProgressEntry(int stepNo, String stepId, String summary) {}

    private record PromptTexts(
            String systemIntro,
            String workflowProgressHeader,
            String workflowProgressStep,
            String taskHeader,
            String systemRulesBegin,
            String systemRulesEnd,
            String inputsHeader,
            String outputFilesHeader,
            String projectChangesHeader,
            String missingDataRule,
            String clarificationRule,
            String clarification,
            String structuredOutput,
            String skillsListHeader,
            String subagentsListHeader,
            String useUpstreamArtifactByPath,
            String useUpstreamArtifactByKeyAndPath,
            String useUpstreamArtifactByValue,
            String useUserFileByValue,
            String useUserFileTruncated,
            String useUserFileByPath
    ) {}
}
