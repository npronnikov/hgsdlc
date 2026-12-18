package ru.hgd.sdlc.adapters.rest.auth;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.UUID;

public record UpdateUserRequest(
        @JsonProperty("display_name") String displayName,
        @JsonProperty("roles") List<String> roles,
        @JsonProperty("global_role") String globalRole,
        @JsonProperty("team_role") String teamRole,
        @JsonProperty("team_id") UUID teamId,
        @JsonProperty("enabled") Boolean enabled,
        @JsonProperty("reason") String reason
) {}
