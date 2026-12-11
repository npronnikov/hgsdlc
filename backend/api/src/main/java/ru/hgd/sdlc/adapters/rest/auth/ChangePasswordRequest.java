package ru.hgd.sdlc.adapters.rest.auth;

import com.fasterxml.jackson.annotation.JsonProperty;

public record ChangePasswordRequest(
        @JsonProperty("password") String password
) {}
