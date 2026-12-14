package ru.hgd.sdlc.application.assistant.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

// In application layer (not domain): ArchUnit forbids com.fasterxml imports in domain.
// Captures the LIVE (unsaved) editor state shipped from the Flow Editor so the
// assistant can reason about edits the user has not yet saved. Wire keys are
// camelCase (frontend serializes object keys verbatim, no global snake_case strategy).
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public record ChatChange(
        String currentYaml,
        String selectedNodeId,
        List<String> validationErrors,
        String selectedNodeExecutionId,
        String flowCanonicalName,
        Boolean draftDirty,
        String tab,
        BenchmarkAssistantContext benchmark
) {
    public ChatChange(String currentYaml, String selectedNodeId, List<String> validationErrors,
                      String selectedNodeExecutionId, String flowCanonicalName, Boolean draftDirty, String tab) {
        this(currentYaml, selectedNodeId, validationErrors, selectedNodeExecutionId, flowCanonicalName, draftDirty, tab, null);
    }

    public ChatChange(String currentYaml, String selectedNodeId, List<String> validationErrors) {
        this(currentYaml, selectedNodeId, validationErrors, null, null, null, null);
    }

    public ChatChange {
        validationErrors = validationErrors == null ? List.of() : validationErrors;
    }
}
