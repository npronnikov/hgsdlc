package ru.hgd.sdlc.application.assistant.service;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.util.LinkedHashMap;
import java.util.Map;

public class AssistantNdjson {
    private final ObjectMapper objectMapper;

    public AssistantNdjson(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public void writeError(OutputStream out, String code, String message) throws IOException {
        writeLine(out, errorEvent(code, message, ""));
    }

    public void writeLine(OutputStream out, Object event) throws IOException {
        synchronized (out) {
            out.write(objectMapper.writeValueAsBytes(event));
            out.write('\n');
            out.flush();
        }
    }

    public static Map<String, Object> errorEvent(String code, String message, String detail) {
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", "error");
        event.put("code", code);
        event.put("message", message == null ? "" : message);
        // Agent-side diagnosis (e.g. "ACP agent error -32603: Internal error") shown under
        // the whitelisted message; blank for codes without an agent-originated cause.
        if (detail != null && !detail.isBlank()) {
            event.put("detail", detail);
        }
        return event;
    }
}
