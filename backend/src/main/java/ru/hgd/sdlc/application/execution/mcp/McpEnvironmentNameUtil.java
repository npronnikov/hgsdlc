package ru.hgd.sdlc.application.execution.mcp;

import java.util.Locale;

public final class McpEnvironmentNameUtil {
    private McpEnvironmentNameUtil() {
    }

    public static String bearerTokenName(String serverName) {
        return "MCP_" + normalize(serverName, "SERVER") + "_BEARER_TOKEN";
    }

    public static String headerSecretName(String serverName, String headerName) {
        return "MCP_" + normalize(serverName, "SERVER") + "_" + normalize(headerName, "HEADER");
    }

    private static String normalize(String value, String fallback) {
        String normalized = value == null ? "" : value.trim()
                .toUpperCase(Locale.ROOT)
                .replaceAll("[^A-Z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
        return normalized.isBlank() ? fallback : normalized;
    }
}
