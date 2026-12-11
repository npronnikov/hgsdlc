package ru.hgd.sdlc.adapters.rest.auth;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.UUID;

public record CreateUserRequest(
        @JsonProperty("username") String username,
        @JsonProperty("display_name") String displayName,
        @JsonProperty("password") String password,
        @JsonProperty("roles") List<String> roles,
        @JsonProperty("global_role") String globalRole,
        @JsonProperty("team_role") String teamRole,
        @JsonProperty("team_id") UUID teamId
) {}
