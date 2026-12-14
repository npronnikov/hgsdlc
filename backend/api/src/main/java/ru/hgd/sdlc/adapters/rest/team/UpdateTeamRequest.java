package ru.hgd.sdlc.adapters.rest.team;

import com.fasterxml.jackson.annotation.JsonProperty;

public record UpdateTeamRequest(
        @JsonProperty("name") String name,
        @JsonProperty("status") String status,
        @JsonProperty("resource_version") Long resourceVersion
) {
}
