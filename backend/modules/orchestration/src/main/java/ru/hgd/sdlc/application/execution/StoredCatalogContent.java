package ru.hgd.sdlc.application.execution;

import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.domain.catalog.skill.SkillFileEntity;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.nio.charset.StandardCharsets;
import java.util.*;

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

    public static String resolveSubagentDefinition(SubagentVersion version) {
        String content = requireContent(version.getDefinitionContent(), "stored definition_content",
                version.getCanonicalName());
        requireChecksum(version.getChecksum(), ChecksumUtil.sha256(content), version.getCanonicalName());
        return content;
    }

    public static void verifySkillPackage(SkillPackageService skillPackages, SkillVersion version, List<SkillFileEntity> files) {
        String canonicalName = version.getCanonicalName();
        Set<String> paths = new HashSet<>();
        List<SkillPackageService.PreparedSkillFile> packageFiles = new ArrayList<>();
        boolean hasEntrypoint = false;
        for (SkillFileEntity file : files) {
            String path;
            try {
                path = skillPackages.normalizePath(file.getPath());
            } catch (ValidationException ex) {
                throw new ValidationException("Invalid stored skill package path for " + canonicalName);
            }
            String content = file.getTextContent();
            // Changeset 038 backfilled exactly one instruction with character length rather than bytes.
            boolean backfilled = files.size() == 1 && Objects.equals(version.getId(), file.getId())
                    && "SKILL.md".equals(path) && !file.isExecutable()
                    && Objects.equals(content, version.getSkillMarkdown());
            if (!Objects.equals(version.getId(), file.getSkillVersionId()) || !path.equals(file.getPath())
                    || !paths.add(path) || "metadata.yaml".equals(path) || content == null
                    || !backfilled && content.getBytes(StandardCharsets.UTF_8).length != file.getSizeBytes()) {
                throw new ValidationException("Invalid stored skill package file for " + canonicalName);
            }
            hasEntrypoint |= "SKILL.md".equals(path) && !content.isBlank();
            packageFiles.add(new SkillPackageService.PreparedSkillFile(path, file.getRole(), file.getMediaType(),
                    file.isExecutable(), content, file.getSizeBytes()));
        }
        if (!hasEntrypoint) {
            throw new ValidationException("Stored skill package is missing SKILL.md for " + canonicalName);
        }
        for (String path : paths) {
            for (int separator = path.indexOf('/'); separator >= 0; separator = path.indexOf('/', separator + 1)) {
                if (paths.contains(path.substring(0, separator))) {
                    throw new ValidationException("Stored skill package paths conflict for " + canonicalName);
                }
            }
        }
        String packageChecksum = skillPackages.computePackageChecksum(packageFiles);
        if (files.size() == 1 && "SKILL.md".equals(files.getFirst().getPath())
                && !files.getFirst().isExecutable() && Objects.equals(files.getFirst().getTextContent(), version.getSkillMarkdown())) {
            String legacyChecksum = ChecksumUtil.sha256(skillPackages.normalizeText(version.getSkillMarkdown()));
            String rawChecksum = ChecksumUtil.sha256(version.getSkillMarkdown());
            String expected = normalizedChecksum(version.getChecksum());
            if (legacyChecksum.equals(expected) || rawChecksum.equals(expected)) return;
        }
        requireChecksum(version.getChecksum(), packageChecksum, canonicalName);
    }

    static void requireChecksum(String storedChecksum, String actualChecksum, String canonicalName) {
        if (!actualChecksum.equals(normalizedChecksum(storedChecksum))) {
            throw new ValidationException("Stored catalog content checksum is missing or mismatched for " + canonicalName);
        }
    }

    private static String normalizedChecksum(String storedChecksum) {
        String expected = hasInlineContent(storedChecksum) ? storedChecksum.trim().toLowerCase(Locale.ROOT) : "";
        return expected.startsWith("sha256:") ? expected.substring("sha256:".length()) : expected;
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
