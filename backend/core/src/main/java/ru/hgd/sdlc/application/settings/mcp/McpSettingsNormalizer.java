package ru.hgd.sdlc.application.settings.mcp;

import org.springframework.stereotype.Component;

@Component
public class McpSettingsNormalizer {
    public String normalizeCanonicalName(String canonicalName) {
        return canonicalName == null ? "" : canonicalName.trim().toLowerCase();
    }
}
