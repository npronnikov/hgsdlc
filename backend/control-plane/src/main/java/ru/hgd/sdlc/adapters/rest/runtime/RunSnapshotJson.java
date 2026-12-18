package ru.hgd.sdlc.adapters.rest.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

final class RunSnapshotJson {
    private final ObjectMapper objectMapper;

    RunSnapshotJson(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    Object parse(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(rawJson, Object.class);
        } catch (Exception ex) {
            return rawJson;
        }
    }

    Object mcpWarnings(String rawJson) {
        Object parsed = parse(rawJson);
        if (parsed instanceof Map<?, ?> map && map.get("warnings") instanceof List<?> warnings) {
            return warnings;
        }
        return List.of();
    }
}
