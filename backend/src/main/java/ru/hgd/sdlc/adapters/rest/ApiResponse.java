package ru.hgd.sdlc.adapters.rest;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiResponse<T>(
        String status,
        T data,
        Meta meta
) {
    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>("ok", data, Meta.now());
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Meta(
            String traceId,
            Instant timestamp
    ) {
        public static Meta now() {
            return new Meta(null, Instant.now());
        }
    }
}
