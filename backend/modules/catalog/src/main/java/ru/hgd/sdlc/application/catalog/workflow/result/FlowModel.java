package ru.hgd.sdlc.application.catalog.workflow.result;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.*;

import java.util.List;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class FlowModel {
    private String id;
    private String version;

    @JsonProperty("canonical_name")
    private String canonicalName;

    private String title;
    private String description;

    private String status;

    @JsonProperty("start_node_id")
    private String startNodeId;

    @JsonProperty("failure_node_id")
    private String failureNodeId;

    @JsonProperty("coding_agent")
    private String codingAgent;

    @JsonProperty("fail_on_missing_declared_output")
    private Boolean failOnMissingDeclaredOutput;

    @JsonProperty("fail_on_missing_expected_mutation")
    private Boolean failOnMissingExpectedMutation;

    @Builder.Default
    @JsonProperty("multirepository")
    private Boolean multirepository = Boolean.FALSE;

    @JsonProperty("response_schema")
    private JsonNode responseSchema;

    private List<NodeModel> nodes;

    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    private List<FlowGroupModel> groups;

    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    @JsonProperty("env_fields")
    private List<FlowEnvFieldModel> envFields;

    @JsonIgnore
    public boolean isMultirepositoryEnabled() {
        return Boolean.TRUE.equals(multirepository);
    }
}
