package ru.hgd.sdlc.application.catalog.workflow.result;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

/**
 * Результат read-only валидации: старые поля (valid, строковые errors,
 * normalized_assignments) не меняются, violations добавляется аддитивно и
 * отсутствует у старых ответов (NON_NULL).
 */
public record FlowValidationResult(boolean valid, List<String> errors,
        @JsonProperty("normalized_assignments") Map<String, Assignments> normalizedAssignments,
        @JsonInclude(JsonInclude.Include.NON_NULL) List<Map<String, Object>> violations) {

    public FlowValidationResult(boolean valid, List<String> errors, Map<String, Assignments> normalizedAssignments) {
        this(valid, errors, normalizedAssignments, null);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Assignments(String assignee, List<String> reviewers,
            @JsonProperty("allowed_roles") List<String> allowedRoles) {}
}
