package ru.hgd.sdlc.adapters.rest.auth;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

public record UpdateUserRequest(
        @JsonProperty("display_name") String displayName,
        @JsonProperty("roles") List<String> roles,
        @JsonProperty("enabled") Boolean enabled
) {}
