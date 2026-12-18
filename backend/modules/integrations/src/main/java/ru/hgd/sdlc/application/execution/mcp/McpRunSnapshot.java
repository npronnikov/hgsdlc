package ru.hgd.sdlc.application.execution.mcp;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import ru.hgd.sdlc.domain.settings.mcp.McpTransport;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record McpRunSnapshot(
        @JsonProperty("schema_version") int schemaVersion,
        @JsonProperty("created_at") Instant createdAt,
        @JsonProperty("settings") Map<String, Setting> settings,
        @JsonProperty("node_bindings") Map<String, NodeBinding> nodeBindings,
        @JsonProperty("warnings") List<McpRunWarning> warnings
) {
    public McpRunSnapshot {
        settings = settings == null ? Map.of() : Map.copyOf(settings);
        nodeBindings = nodeBindings == null ? Map.of() : Map.copyOf(nodeBindings);
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }

    public record Setting(
            @JsonProperty("transport") McpTransport transport,
            @JsonProperty("config") JsonNode config,
            @JsonProperty("required_env") List<String> requiredEnv
    ) {
        public Setting {
            requiredEnv = requiredEnv == null ? List.of() : List.copyOf(requiredEnv);
        }
    }

    public record NodeBinding(
            @JsonProperty("requested_refs") List<String> requestedRefs,
            @JsonProperty("resolved_refs") List<String> resolvedRefs,
            @JsonProperty("skipped_refs") List<String> skippedRefs
    ) {
        public NodeBinding {
            requestedRefs = requestedRefs == null ? List.of() : List.copyOf(requestedRefs);
            resolvedRefs = resolvedRefs == null ? List.of() : List.copyOf(resolvedRefs);
            skippedRefs = skippedRefs == null ? List.of() : List.copyOf(skippedRefs);
        }
    }
}
