package ru.hgd.sdlc.adapters.rest.auth;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

public record CreateUserRequest(
        @JsonProperty("username") String username,
        @JsonProperty("display_name") String displayName,
        @JsonProperty("password") String password,
        @JsonProperty("roles") List<String> roles
) {}
