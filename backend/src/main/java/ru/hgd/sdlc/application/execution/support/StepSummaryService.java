package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.shared.content.JsonSchemaValidator;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

@Component
public class StepSummaryService {

    private static final Logger log = LoggerFactory.getLogger(StepSummaryService.class);
    private static final String STEP_SUMMARY_FILE_NAME = "step-summary.json";
    private static final String STEP_SUMMARY_AI_SCHEMA_PATH = "schemas/step-summary-ai.schema.json";
    private static final String STEP_SUMMARY_COMMAND_SCHEMA_PATH = "schemas/step-summary-command.schema.json";
    private static final String STEP_SUMMARY_HUMAN_INPUT_SCHEMA_PATH = "schemas/step-summary-human-input.schema.json";
    private static final String STEP_SUMMARY_HUMAN_APPROVAL_SCHEMA_PATH = "schemas/step-summary-human-approval.schema.json";

    private final JsonSchemaValidator jsonSchemaValidator;
    private final ObjectMapper objectMapper;
    private final WorkspacePort workspacePort;
    private final RunWorkspacePaths runWorkspacePaths;
    private final JsonPayloads jsonPayloads;

    public StepSummaryService(
            JsonSchemaValidator jsonSchemaValidator,
            ObjectMapper objectMapper,
            WorkspacePort workspacePort,
            RunWorkspacePaths runWorkspacePaths,
            JsonPayloads jsonPayloads
    ) {
        this.jsonSchemaValidator = jsonSchemaValidator;
        this.objectMapper = objectMapper;
        this.workspacePort = workspacePort;
        this.runWorkspacePaths = runWorkspacePaths;
        this.jsonPayloads = jsonPayloads;
    }

    public String extractStepSummary(RunEntity run, NodeExecutionEntity execution, String stdout) {
        String fileSummary = extractStepSummaryFromFile(run, execution);
        if (fileSummary != null) {
            return fileSummary;
        }
        return extractStepSummaryFromStdout(stdout);
    }

    public Path resolveStepSummaryPath(RunEntity run, NodeExecutionEntity execution) {
        return runWorkspacePaths.resolveNodeExecutionRoot(run, execution).resolve(STEP_SUMMARY_FILE_NAME);
    }

    public void validateStepSummaryOrThrow(String stepSummaryJson, String nodeKind, String nodeId, int attemptNo) {
        String schemaPath = resolveStepSummarySchemaPath(nodeKind);
        if (schemaPath == null) {
            return;
        }
        try {
            JsonNode root = objectMapper.readTree(stepSummaryJson);
            jsonSchemaValidator.validate(root, schemaPath);
        } catch (ValidationException ex) {
            throw new RunStepService.NodeFailureException(
                    "NODE_SUMMARY_VALIDATION_FAILED",
                    "Step summary validation failed for node " + nodeId + ": " + ex.getMessage(),
                    false,
                    jsonPayloads.mapOf(
                            "node_id", nodeId,
                            "attempt", attemptNo,
                            "node_kind", nodeKind,
                            "schema_path", schemaPath,
                            "error", ex.getMessage()
                    )
            );
        } catch (Exception ex) {
            throw new RunStepService.NodeFailureException(
                    "NODE_SUMMARY_VALIDATION_FAILED",
                    "Step summary is not a valid JSON object for node " + nodeId,
                    false,
                    jsonPayloads.mapOf(
                            "node_id", nodeId,
                            "attempt", attemptNo,
                            "node_kind", nodeKind
                    )
            );
        }
    }

    public String extractStepSummaryRoute(String stepSummaryJson) {
        if (stepSummaryJson == null) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(stepSummaryJson);
            return TextUtil.trimToNull(root.path("route").asText(null));
        } catch (Exception ignored) {
            return null;
        }
    }

    public String extractStringFromJson(String json, String field) {
        if (json == null || field == null) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(json);
            return TextUtil.trimToNull(root.path(field).asText(null));
        } catch (Exception ignored) {
            return null;
        }
    }

    public Boolean extractBooleanFromJson(String json, String field) {
        if (json == null || field == null) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(json);
            JsonNode valueNode = root.path(field);
            return valueNode.isBoolean() ? valueNode.booleanValue() : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private String extractStepSummaryFromFile(RunEntity run, NodeExecutionEntity execution) {
        Path summaryPath = resolveStepSummaryPath(run, execution);
        if (!workspacePort.exists(summaryPath) || workspacePort.isDirectory(summaryPath)) {
            return null;
        }
        try {
            String raw = workspacePort.readString(summaryPath, StandardCharsets.UTF_8);
            return parseStepSummary(raw);
        } catch (IOException ex) {
            log.warn("Failed to read step summary file at {}: {}", summaryPath, ex.getMessage());
            return null;
        }
    }

    private String extractStepSummaryFromStdout(String stdout) {
        if (stdout == null) {
            return null;
        }
        int markerIdx = stdout.lastIndexOf("STEP_SUMMARY:");
        if (markerIdx < 0) {
            return null;
        }
        String after = stdout.substring(markerIdx + "STEP_SUMMARY:".length());
        int jsonBlockStart = after.indexOf("```json");
        if (jsonBlockStart < 0) {
            return null;
        }
        int contentStart = after.indexOf('\n', jsonBlockStart);
        if (contentStart < 0) {
            return null;
        }
        contentStart++;
        int jsonEnd = after.indexOf("```", contentStart);
        if (jsonEnd < 0) {
            return null;
        }
        String json = after.substring(contentStart, jsonEnd).trim();
        return parseStepSummary(json);
    }

    private String parseStepSummary(String rawJson) {
        String json = TextUtil.trimToNull(rawJson);
        if (json == null) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(json);
            if (!root.isObject()) {
                return null;
            }
            return json;
        } catch (Exception ignored) {
            return null;
        }
    }

    private String resolveStepSummarySchemaPath(String nodeKind) {
        String normalized = TextUtil.normalize(nodeKind);
        if (normalized == null || normalized.isBlank()) {
            return null;
        }
        return switch (normalized) {
            case NodeKind.AI -> STEP_SUMMARY_AI_SCHEMA_PATH;
            case NodeKind.COMMAND -> STEP_SUMMARY_COMMAND_SCHEMA_PATH;
            case NodeKind.HUMAN_INPUT -> STEP_SUMMARY_HUMAN_INPUT_SCHEMA_PATH;
            case NodeKind.HUMAN_APPROVAL -> STEP_SUMMARY_HUMAN_APPROVAL_SCHEMA_PATH;
            default -> null;
        };
    }
}
