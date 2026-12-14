package ru.hgd.sdlc.application.catalog.workflow.result;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;

public record FlowValidationResult(boolean valid, List<String> errors,
        @JsonProperty("normalized_assignments") Map<String, Assignments> normalizedAssignments) {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Assignments(String assignee, List<String> reviewers,
            @JsonProperty("allowed_roles") List<String> allowedRoles) {}
}
