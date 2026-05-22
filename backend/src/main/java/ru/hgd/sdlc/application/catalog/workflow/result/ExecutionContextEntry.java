package ru.hgd.sdlc.application.catalog.workflow.result;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.*;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class ExecutionContextEntry {
    private String type;
    private String path;
    private String scope;
    private Boolean required;
    private Boolean modifiable;

    @JsonProperty("node_id")
    private String nodeId;

    @JsonProperty("transfer_mode")
    private String transferMode;
}
