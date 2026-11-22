package ru.hgd.sdlc.application.catalog.workflow.result;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.*;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class NodeModel {
    private String id;
    private String title;
    private String description;
    private String type;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonProperty("group_id")
    private String groupId;

    @JsonProperty("node_kind")
    private String nodeKind;

    @JsonProperty("gate_kind")
    private String gateKind;

    @JsonProperty("execution_context")
    private List<ExecutionContextEntry> executionContext;

    private String instruction;
    private String model;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private AiClarificationConfig clarification;

    @JsonProperty("skill_refs")
    private List<String> skillRefs;

    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    @JsonProperty("subagent_refs")
    private List<String> subagentRefs;

    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    @JsonProperty("mcp_refs")
    private List<String> mcpRefs;

    @JsonProperty("response_schema")
    private JsonNode responseSchema;

    @JsonProperty("produced_artifacts")
    private List<PathRequirement> producedArtifacts;

    @JsonProperty("expected_mutations")
    private List<PathRequirement> expectedMutations;

    @JsonProperty("input_artifact")
    private String inputArtifact;

    @JsonProperty("output_artifact")
    private String outputArtifact;

    @JsonProperty("review_artifacts")
    private List<String> reviewArtifacts;

    @JsonProperty("allowed_actions")
    private List<String> allowedActions;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonProperty("allowed_roles")
    private List<String> allowedRoles;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private String assignee;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private List<String> reviewers;

    @JsonProperty("completion_policy")
    private JsonNode completionPolicy;

    @JsonProperty("user_instructions")
    private String userInstructions;

    @JsonProperty("command_engine")
    private String commandEngine;

    @JsonProperty("command_spec")
    private JsonNode commandSpec;

    @JsonProperty("success_exit_codes")
    private List<Integer> successExitCodes;

    @JsonProperty("max_failure_transitions")
    private Integer maxFailureTransitions;

    @JsonProperty("retry_policy")
    private JsonNode retryPolicy;

    @JsonProperty("routing_type")
    private String routingType;

    private Boolean idempotent;

    // external_gate: объявляет только provider type; конфигурация и секрет
    // выбираются late binding-ом при старте Run
    @JsonProperty("adapter")
    private Map<String, Object> adapter;

    @JsonIgnore
    public String getAdapterType() {
        if (adapter == null) {
            return null;
        }
        Object type = adapter.get("type");
        return type instanceof String s ? s : null;
    }

    // Handlers: on_success, on_failure, on_submit, on_approve, on_rework, and custom on_* entries.
    // Stored as a map keyed by handler name; serialized/deserialized via @JsonAnySetter/@JsonAnyGetter.
    @JsonIgnore
    @Getter(AccessLevel.NONE)
    @Builder.Default
    private Map<String, HandlerConfig> handlers = new LinkedHashMap<>();

    @JsonAnySetter
    public void setHandlerProperty(String key, Object value) {
        if (key == null) {
            return;
        }
        if (this.handlers == null) {
            this.handlers = new LinkedHashMap<>();
        }
        HandlerConfig config = toHandlerConfig(value);
        if (config != null) {
            this.handlers.put(key, config);
        }
    }

    @JsonAnyGetter
    public Map<String, HandlerConfig> getHandlers() {
        return this.handlers == null ? Collections.emptyMap() : Collections.unmodifiableMap(this.handlers);
    }

    public HandlerConfig getHandler(String name) {
        if (this.handlers == null || name == null) {
            return null;
        }
        return this.handlers.get(name);
    }

    public String getHandlerTransition(String name) {
        HandlerConfig h = getHandler(name);
        return h == null ? null : h.getTransition();
    }

    @SuppressWarnings("unchecked")
    private HandlerConfig toHandlerConfig(Object value) {
        if (value instanceof Map<?, ?> map) {
            String transition = map.get("transition") instanceof String s ? s : null;
            Object mlc = map.get("max_loop_count");
            Integer maxLoopCount = mlc instanceof Number n ? n.intValue() : null;
            String sessionPolicy = map.get("session_policy") instanceof String s ? s : null;
            Boolean keepChanges = map.get("keep_changes") instanceof Boolean b ? b : null;
            return new HandlerConfig(transition, maxLoopCount, sessionPolicy, keepChanges);
        }
        return null;
    }
}
