package ru.hgd.sdlc.application.auth.result;

import java.util.List;
import java.util.Map;

public record RoleCatalogResult(List<Descriptor> roles, Map<String, List<String>> assignments,
        Map<String, Object> defaults, Map<String, Boolean> constraints) {
    public record Descriptor(String id, String scope, String label, String color, String category, String approvalLabel) {}
}
