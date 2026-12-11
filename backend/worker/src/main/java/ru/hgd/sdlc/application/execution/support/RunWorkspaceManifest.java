package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;
import java.util.Objects;

public record RunWorkspaceManifest(
        @JsonProperty("schema_version") int schemaVersion,
        @JsonProperty("checkout") RunCheckoutPlan checkout,
        @JsonProperty("context_paths") List<String> contextPaths,
        @JsonProperty("file_hashes") Map<String, String> fileHashes
) {
    public RunWorkspaceManifest {
        Objects.requireNonNull(checkout);
        contextPaths = List.copyOf(contextPaths);
        fileHashes = Map.copyOf(fileHashes);
    }
}
