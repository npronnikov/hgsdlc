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
public class HandlerConfig {
    private String transition;

    @JsonProperty("max_loop_count")
    private Integer maxLoopCount;

    @JsonProperty("session_policy")
    private String sessionPolicy;

    @JsonProperty("keep_changes")
    private Boolean keepChanges;

    @JsonProperty("append_to_feature_request")
    private Boolean appendToFeatureRequest;
}
