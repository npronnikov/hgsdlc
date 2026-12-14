package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

public final class RunUserFileManifest {
    public static final String USER_CTX_PREFIX = ".hgsdlc/user_ctx/";

    private static final ObjectMapper MANIFEST_OBJECT_MAPPER = new ObjectMapper();

    private RunUserFileManifest() {}

    public static List<String> parseUserFileEntries(String manifestJson) {
        return parseManifestEntries(manifestJson).stream()
                .filter(entry -> entry.startsWith(USER_CTX_PREFIX))
                .toList();
    }

    public static List<String> parseManifestEntries(String manifestJson) {
        if (manifestJson == null || manifestJson.isBlank()) {
            return List.of();
        }
        try {
            List<?> values = MANIFEST_OBJECT_MAPPER.readValue(manifestJson, List.class);
            List<String> result = new ArrayList<>();
            for (Object value : values) {
                if (value instanceof String stringValue && !stringValue.isBlank()) {
                    result.add(stringValue);
                }
            }
            return result;
        } catch (Exception ex) {
            return List.of();
        }
    }
}
