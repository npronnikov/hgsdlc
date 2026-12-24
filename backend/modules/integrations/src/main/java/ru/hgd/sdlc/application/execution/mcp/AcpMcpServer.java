package ru.hgd.sdlc.application.execution.mcp;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiFunction;

/** In-memory ACP v1 payload. Never persist it in a Run snapshot or log the wire representation. */
public sealed interface AcpMcpServer {
    static boolean supports(String agent) {
        return switch (agent) {
            case "codex", "claude", "qwen", "gigacode" -> true;
            case null, default -> false;
        };
    }

    String name();

    default boolean http() {
        return this instanceof Http;
    }

    default List<String> sensitiveValues() {
        List<Entry> entries = this instanceof Http h ? h.headers() : ((Stdio) this).env();
        var values = new ArrayList<String>();
        for (var entry : entries) {
            if (!entry.sensitive()) continue;
            values.add(entry.value());
            if (entry.value().startsWith("Bearer ")) values.add(entry.value().substring(7));
        }
        return values;
    }

    record Entry(String name, String value, @JsonIgnore boolean sensitive) {
        public Entry(String name, String value) {
            this(name, value, true);
        }

        @Override public String toString() { return name + "=[redacted]"; }
    }

    record Stdio(String name, String command, List<String> args, List<Entry> env) implements AcpMcpServer {
        public Stdio {
            args = List.copyOf(args);
            env = List.copyOf(env);
        }

        @Override public String toString() { return "Stdio[" + name + "]"; }
    }

    record Http(String name, String url, List<Entry> headers) implements AcpMcpServer {
        public Http {
            headers = List.copyOf(headers);
        }

        @JsonProperty("type") public String type() { return "http"; }

        @Override public String toString() { return "Http[" + name + "]"; }
    }

    static String unsupportedOption(McpRunSnapshot.Setting setting) {
        var connection = setting.config().path("connection");
        var allowed = setting.transport() == McpTransport.HTTP
                ? Set.of("type", "url", "auth", "description", "cwd")
                : Set.of("type", "command", "args", "cwd", "description");
        var fields = connection.fieldNames();
        while (fields.hasNext()) {
            String key = fields.next();
            if (setting.transport() == McpTransport.HTTP && "httpUrl".equals(key)
                    && connection.path("url").equals(connection.get(key))) continue;
            if (!allowed.contains(key)) return key;
        }
        return null;
    }

    static AcpMcpServer from(String name, McpRunSnapshot.Setting setting,
                             BiFunction<String, JsonNode, String> resolveSecret) {
        var config = setting.config();
        var connection = config.path("connection");
        boolean http = setting.transport() == McpTransport.HTTP;
        var entries = new ArrayList<Entry>();
        var auth = connection.path("auth");
        boolean bearer = http && "BEARER".equalsIgnoreCase(auth.path("type").asText().trim());
        // Older snapshots can predate validation of duplicate headers and environment variables.
        var names = new HashSet<String>();
        if (bearer) {
            names.add("authorization");
            entries.add(new Entry("Authorization", "Bearer " + value(auth.path("token"), "auth:bearer", resolveSecret)));
        }
        for (var entry : config.path(http ? "headers" : "environment")) {
            String key = entry.path("name").asText().trim();
            if (!names.add(McpEnvironmentNameUtil.comparisonKey(setting.transport(), key))) {
                String field = http ? "HTTP headers" : "environment variables";
                throw new ValidationException("Conflicting " + field + " for MCP server '" + name + "'");
            }
            JsonNode field = entry.path("value");
            String binding = (http ? "header:" : "env:") + key;
            entries.add(new Entry(key, value(field, binding, resolveSecret),
                    !plain(field) || "Authorization".equalsIgnoreCase(key)));
        }
        if (http) return new Http(name, connection.path("url").asText(), entries);
        var args = new ArrayList<String>();
        for (var arg : connection.path("args")) args.add(arg.asText());
        return new Stdio(name, connection.path("command").asText(), args, entries);
    }

    private static boolean plain(JsonNode field) {
        return "PLAIN".equalsIgnoreCase(field.path("kind").asText().trim());
    }

    private static String value(JsonNode field, String binding, BiFunction<String, JsonNode, String> resolveSecret) {
        if (plain(field)) return field.path("value").asText();
        String value = resolveSecret.apply(binding, field);
        if (value == null) throw new ValidationException("Missing MCP credential for " + binding);
        return value;
    }
}
