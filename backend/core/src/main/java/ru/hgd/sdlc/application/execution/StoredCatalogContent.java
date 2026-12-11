package ru.hgd.sdlc.application.execution;

import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.util.Locale;

public final class StoredCatalogContent {
    private StoredCatalogContent() {
    }

    public static String resolveFlowYaml(FlowVersion version) {
        String content = requireContent(version.getFlowYaml(), "stored flow_yaml", version.getCanonicalName());
        String checksum = version.getChecksum();
        // Saved Flow drafts intentionally have no checksum until publication.
        if (version.getStatus() != FlowStatus.DRAFT || hasInlineContent(checksum)) {
            requireChecksum(checksum, ChecksumUtil.sha256(content), version.getCanonicalName());
        }
        return content;
    }

    static void requireChecksum(String storedChecksum, String actualChecksum, String canonicalName) {
        String expected = hasInlineContent(storedChecksum)
                ? storedChecksum.trim().toLowerCase(Locale.ROOT) : "";
        if (expected.startsWith("sha256:")) {
            expected = expected.substring("sha256:".length());
        }
        if (!actualChecksum.equals(expected)) {
            throw new ValidationException("Stored catalog content checksum is missing or mismatched for " + canonicalName);
        }
    }

    static boolean hasInlineContent(String content) {
        return content != null && !content.isBlank();
    }

    static String requireContent(String content, String fieldName, String canonicalName) {
        if (content == null || content.isBlank()) {
            String target = canonicalName == null || canonicalName.isBlank() ? "catalog entity" : canonicalName;
            throw new ValidationException(fieldName + " is empty for " + target);
        }
        return content;
    }
}
