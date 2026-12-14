package ru.hgd.sdlc.adapters.rest.team;

import com.fasterxml.jackson.annotation.JsonProperty;

public record CreateTeamRequest(
        @JsonProperty("name") String name
) {
}
