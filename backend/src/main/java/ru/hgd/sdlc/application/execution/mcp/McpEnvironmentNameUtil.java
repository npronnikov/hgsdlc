package ru.hgd.sdlc.application.execution.mcp;

import com.fasterxml.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

public final class McpEnvironmentNameUtil {
    private McpEnvironmentNameUtil() {
    }

    public static String bearerTokenName(JsonNode secret, String serverName) {
        return secretName(secret, serverName + "\0auth:bearer");
    }

    public static String headerSecretName(JsonNode secret, String serverName, String headerName) {
        return secretName(secret, serverName + "\0header:" + headerName);
    }

    private static String secretName(JsonNode secret, String previewScope) {
        String secretId = secret == null ? "" : secret.path("secret_id").asText("");
        try {
            String compactId = UUID.fromString(secretId).toString().replace("-", "").toUpperCase();
            return "MCP_SECRET_" + compactId;
        } catch (IllegalArgumentException ex) {
            return "MCP_PREVIEW_" + sha256(previewScope == null ? "" : previewScope);
        }
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().withUpperCase().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }
}
