package ru.hgd.sdlc.application.assistant.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;

/** Client selection and unsaved form only; persisted results are always read on the server. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BenchmarkAssistantContext(String projectId, String benchmarkId, String evaluationId,
        String tab, String step, String language, Draft draft, List<String> validationErrors) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Draft(String referenceFlow, String challengerFlow, String basketId, String runModel,
            String gateMode, List<String> aliases, List<String> envKeys, Judge judge) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Judge(String name, String model, List<String> skills, List<String> subagents,
            String additionalInstruction, String additionalSchemaJson) {}
}
