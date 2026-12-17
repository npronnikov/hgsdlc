package ru.hgd.sdlc.application.settings.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import ru.hgd.sdlc.application.execution.mcp.McpSecretBinding;

import java.net.URI;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/** Drafts may reuse only active bindings. Retired IDs remain available to existing Run snapshots. */
final class McpSavedSecrets {
    private static final Pattern HTTP_ORIGIN = Pattern.compile("https?://[^/?#]+", Pattern.CASE_INSENSITIVE);
    private final UUID serverId;
    private final McpServerSecretRepository repository;
    private final List<McpSecretBinding> active;

    McpSavedSecrets(UUID serverId, JsonNode stored, JsonNode draft, McpServerSecretRepository repository) {
        this.serverId = serverId;
        this.repository = repository;
        active = sameEndpoint(stored, draft)
                ? McpSecretBinding.from(stored.path("server_name").asText(), stored) : List.of();
    }

    void requireActive(McpSecretBinding binding) {
        if (serverId == null) throw unavailable();
        boolean header = binding.key().startsWith("header:");
        boolean found = active.stream().anyMatch(saved -> saved.secretId().equals(binding.secretId())
                && (header ? saved.key().equalsIgnoreCase(binding.key()) : saved.key().equals(binding.key())));
        if (!found) throw new McpValidationException("NEW_SECRET_REQUIRED", "Enter a new secret for this endpoint");
    }

    String require(McpSecretBinding binding) {
        requireActive(binding);
        try {
            return repository.findById(UUID.fromString(binding.secretId()))
                    .filter(secret -> serverId.equals(secret.getServerId()))
                    .orElseThrow(this::unavailable).getSecretValue();
        } catch (IllegalArgumentException ex) {
            throw unavailable();
        }
    }

    static boolean ambiguousUrl(JsonNode config) {
        var connection = config.path("connection");
        return "REMOTE_ENDPOINT".equalsIgnoreCase(connection.path("type").asText().trim())
                && connection.has("httpUrl") && !connection.path("httpUrl").equals(connection.path("url"));
    }

    static void requireSingleUrl(JsonNode draft) {
        if (ambiguousUrl(draft)) {
            throw new McpValidationException("AMBIGUOUS_URL");
        }
    }

    private McpValidationException unavailable() {
        return new McpValidationException("SECRET_UNAVAILABLE");
    }

    private static boolean sameEndpoint(JsonNode stored, JsonNode draft) {
        if (stored == null || draft == null) return false;
        String type = stored.at("/connection/type").asText().trim();
        if (!type.equalsIgnoreCase(draft.at("/connection/type").asText().trim())) return false;
        if (ambiguousUrl(stored) || ambiguousUrl(draft)) {
            // Diagnostics reject conflicting URLs. Existing records can still be saved unchanged.
            return draft.equals(stored);
        }
        return "LOCAL_COMMAND".equalsIgnoreCase(type)
                || sameHttpOrigin(stored.at("/connection/url").asText(), draft.at("/connection/url").asText());
    }

    private static boolean sameHttpOrigin(String storedUrl, String draftUrl) {
        if (storedUrl.equals(draftUrl)) return true;
        // Paths and queries may contain agent placeholders that are not valid URI syntax.
        var savedOrigin = HTTP_ORIGIN.matcher(storedUrl);
        var newOrigin = HTTP_ORIGIN.matcher(draftUrl);
        if (!savedOrigin.lookingAt() || !newOrigin.lookingAt()) return false;
        try {
            URI stored = URI.create(savedOrigin.group());
            URI draft = URI.create(newOrigin.group());
            if (!stored.getScheme().equalsIgnoreCase(draft.getScheme())) return false;
            if (stored.getHost() == null || draft.getHost() == null) {
                // URI leaves the host unset for Unicode names and some internal service names.
                return stored.getRawAuthority() != null && stored.getRawAuthority().equals(draft.getRawAuthority());
            }
            return stored.getHost().equalsIgnoreCase(draft.getHost()) && effectivePort(stored) == effectivePort(draft);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() != -1) return uri.getPort();
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }
}
