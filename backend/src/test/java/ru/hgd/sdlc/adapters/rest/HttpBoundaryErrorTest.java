package ru.hgd.sdlc.adapters.rest;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * V13/V11: parsing и HTTP protocol boundary — path-aware проекция type/format
 * отказов без raw parser source и штатные 400/405/415 вместо 500.
 */
class HttpBoundaryErrorTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new BoundaryProbe())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void invalidUuidQueryParamGetsInvalidFormatWithFieldPath() throws Exception {
        mockMvc.perform(get("/api/probe/by-id").param("id", "not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("validation_error"))
                .andExpect(jsonPath("$.error.details.violations[0].code").value("invalid_format"))
                .andExpect(jsonPath("$.error.details.violations[0].location").value("query"))
                .andExpect(jsonPath("$.error.details.violations[0].path").value("/id"));
    }

    @Test
    void invalidNumberQueryParamGetsInvalidType() throws Exception {
        mockMvc.perform(get("/api/probe/by-id").param("id", validUuid()).param("limit", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.details.violations[0].code").value("invalid_type"))
                .andExpect(jsonPath("$.error.details.violations[0].path").value("/limit"))
                .andExpect(jsonPath("$.error.details.violations[0].params.expected_type").value("int"));
    }

    @Test
    void missingRequiredQueryParamGets400WithRequiredViolation() throws Exception {
        mockMvc.perform(get("/api/probe/required"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("validation_error"))
                .andExpect(jsonPath("$.error.details.violations[0].code").value("required"))
                .andExpect(jsonPath("$.error.details.violations[0].location").value("query"))
                .andExpect(jsonPath("$.error.details.violations[0].path").value("/resource_version"));
    }

    @Test
    void malformedJsonBodyGetsFormatViolationWithCoordinates() throws Exception {
        mockMvc.perform(post("/api/probe/echo")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \"x\","))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.details.violations[0].code").value("invalid_format"))
                .andExpect(jsonPath("$.error.details.violations[0].message")
                        .value(org.hamcrest.Matchers.containsString("not valid JSON")));
    }

    @Test
    void wrongTypeInBodyGetsTypedViolationWithoutRejectedValue() throws Exception {
        String body = """
                {"name": "ok", "project_id": "SENTINEL-SECRET-UUID", "limit": "not-a-number"}
                """;
        mockMvc.perform(post("/api/probe/echo")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.details.violations[0].code").value("invalid_format"))
                .andExpect(jsonPath("$.error.details.violations[0].location").value("body"))
                .andExpect(jsonPath("$.error.details.violations[0].path").value("/project_id"))
                .andExpect(result -> {
                    String json = result.getResponse().getContentAsString();
                    org.junit.jupiter.api.Assertions.assertFalse(json.contains("SENTINEL-SECRET"),
                            "response must not echo the rejected value");
                });
    }

    @Test
    void unsupportedMethodReturns405WithAllowHeader() throws Exception {
        mockMvc.perform(delete("/api/probe/by-id").param("id", validUuid()))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", org.hamcrest.Matchers.containsString("GET")))
                .andExpect(jsonPath("$.error.code").value("method_not_allowed"));
    }

    @Test
    void unsupportedContentTypeReturns415() throws Exception {
        mockMvc.perform(post("/api/probe/echo")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content("plain"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.error.code").value("unsupported_media_type"));
    }

    @Test
    void jacksonPathReferenceConvertsToJsonPointer() {
        var mapping = new com.fasterxml.jackson.databind.JsonMappingException(null, "boom");
        mapping.prependPath(new com.fasterxml.jackson.databind.JsonMappingException.Reference(
                (com.fasterxml.jackson.core.JsonParser) null, "id"));
        mapping.prependPath(new com.fasterxml.jackson.databind.JsonMappingException.Reference(
                (com.fasterxml.jackson.core.JsonParser) null, 2));
        mapping.prependPath(new com.fasterxml.jackson.databind.JsonMappingException.Reference(
                (com.fasterxml.jackson.core.JsonParser) null, "nodes"));
        mapping.prependPath(new com.fasterxml.jackson.databind.JsonMappingException.Reference(
                (com.fasterxml.jackson.core.JsonParser) null, "flow_yaml"));
        org.junit.jupiter.api.Assertions.assertEquals("/flow_yaml/nodes/2/id",
                GlobalExceptionHandler.jacksonPathToJsonPointer(mapping));
        org.junit.jupiter.api.Assertions.assertEquals("",
                GlobalExceptionHandler.jacksonPathToJsonPointer(
                        new com.fasterxml.jackson.databind.JsonMappingException(null, "empty")));
    }

    private static String validUuid() {
        return UUID.randomUUID().toString();
    }

    @RestController
    static class BoundaryProbe {

        @GetMapping("/api/probe/by-id")
        public Map<String, Object> byId(@RequestParam UUID id,
                                        @RequestParam(required = false) int limit) {
            return Map.of("id", id);
        }

        @GetMapping("/api/probe/required")
        public Map<String, Object> required(@RequestParam(name = "resource_version") long resourceVersion) {
            return Map.of("v", resourceVersion);
        }

        @PostMapping("/api/probe/echo")
        public ProbeDto echo(@RequestBody ProbeDto dto) {
            return dto;
        }
    }

    static class ProbeDto {
        public String name;
        @JsonProperty("project_id")
        public UUID projectId;
        public List<String> tags;
        public Instant expiresAt;
    }
}
