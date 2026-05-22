package ru.hgd.sdlc.adapters.rest;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiError(
        String status,
        ErrorBody error,
        Meta meta
) {
    public static ApiError of(String code, String message) {
        return of(code, message, null);
    }

    public static ApiError of(String code, String message, Map<String, Object> details) {
        return new ApiError("error", new ErrorBody(code, message, details), Meta.now());
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ErrorBody(
            String code,
            String message,
            Map<String, Object> details
    ) {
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
