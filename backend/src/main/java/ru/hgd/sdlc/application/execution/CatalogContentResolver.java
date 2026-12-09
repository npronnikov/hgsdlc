package ru.hgd.sdlc.application.execution;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.catalog.skill.SkillFileEntity;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

@Component
public class CatalogContentResolver {
    private static final Logger log = LoggerFactory.getLogger(CatalogContentResolver.class);
    private static final String TEAM_SCOPE = "team";
    private static final String ORGANIZATION_SCOPE = "organization";

    private final SettingsService settingsService;
    private final WorkspacePort workspacePort;
    private final SkillPackageService skillPackages;

    public CatalogContentResolver(SettingsService settingsService, WorkspacePort workspacePort,
            SkillPackageService skillPackages) {
        this.settingsService = settingsService;
        this.workspacePort = workspacePort;
        this.skillPackages = skillPackages;
    }

    public String resolveRuntimeFlowYaml(FlowVersion version) {
        String content = requireContent(version.getFlowYaml(), "stored flow_yaml", version.getCanonicalName());
        String checksum = version.getChecksum();
        // Saved Flow drafts intentionally have no checksum until publication.
        if (version.getStatus() != FlowStatus.DRAFT || hasInlineContent(checksum)) {
            requireChecksum(checksum, ChecksumUtil.sha256(content), version.getCanonicalName());
        }
        return content;
    }

    public String resolveRuntimeSubagentDefinition(SubagentVersion version) {
        String content = requireContent(version.getDefinitionContent(), "stored definition_content",
                version.getCanonicalName());
        requireChecksum(version.getChecksum(), ChecksumUtil.sha256(content), version.getCanonicalName());
        return content;
    }

    public void verifyRuntimeSkillPackage(SkillVersion version, List<SkillFileEntity> files) {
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
            if (!Objects.equals(version.getId(), file.getSkillVersionId()) || !path.equals(file.getPath())
                    || !paths.add(path) || "metadata.yaml".equals(path) || content == null
                    || content.getBytes(StandardCharsets.UTF_8).length != file.getSizeBytes()) {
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
        requireChecksum(version.getChecksum(), skillPackages.computePackageChecksum(packageFiles), canonicalName);
    }

    private void requireChecksum(String storedChecksum, String actualChecksum, String canonicalName) {
        String expected = hasInlineContent(storedChecksum)
                ? storedChecksum.trim().toLowerCase(Locale.ROOT) : "";
        if (expected.startsWith("sha256:")) {
            expected = expected.substring("sha256:".length());
        }
        if (!actualChecksum.equals(expected)) {
            throw new ValidationException("Stored catalog content checksum is missing or mismatched for " + canonicalName);
        }
    }

    public String resolveFlowYaml(FlowVersion flowVersion) {
        if (flowVersion == null) {
            throw new ValidationException("Flow version is required");
        }
        if (isTeamScope(flowVersion.getScope())) {
            return requireContent(flowVersion.getFlowYaml(), "flow_yaml", flowVersion.getCanonicalName());
        }
        if (hasInlineContent(flowVersion.getFlowYaml())) {
            return flowVersion.getFlowYaml();
        }
        String fallbackPath = "flows/" + flowVersion.getFlowId() + "/" + flowVersion.getVersion();
        return readFromMirror(resolveSourcePath(flowVersion.getSourcePath(), fallbackPath), "FLOW.yaml");
    }

    public String resolveSkillMarkdown(SkillVersion skillVersion) {
        if (skillVersion == null) {
            throw new ValidationException("Skill version is required");
        }
        if (isTeamScope(skillVersion.getScope())) {
            return requireContent(skillVersion.getSkillMarkdown(), "skill_markdown", skillVersion.getCanonicalName());
        }
        if (hasInlineContent(skillVersion.getSkillMarkdown())) {
            return skillVersion.getSkillMarkdown();
        }
        String fallbackPath = "skills/" + skillVersion.getSkillId() + "/" + skillVersion.getVersion();
        return readFromMirror(resolveSourcePath(skillVersion.getSourcePath(), fallbackPath), "SKILL.md");
    }

    public String resolveSubagentDefinition(SubagentVersion subagentVersion) {
        if (subagentVersion == null) {
            throw new ValidationException("Subagent version is required");
        }
        if (isTeamScope(subagentVersion.getScope())) {
            return requireContent(subagentVersion.getDefinitionContent(), "definition_content", subagentVersion.getCanonicalName());
        }
        if (hasInlineContent(subagentVersion.getDefinitionContent())) {
            return subagentVersion.getDefinitionContent();
        }
        String fallbackPath = "subagents/" + subagentVersion.getSubagentId() + "/" + subagentVersion.getVersion();
        String defaultFileName = isCodex(subagentVersion) ? subagentVersion.getSubagentId() + ".toml" : subagentVersion.getSubagentId() + ".md";
        return readFromMirror(resolveSourcePath(subagentVersion.getSourcePath(), fallbackPath), defaultFileName);
    }

    private String readFromMirror(String sourcePath, String defaultFileName) {
        String repoUrl = settingsService.getCatalogRepoUrl();
        if (repoUrl == null || repoUrl.isBlank()) {
            throw new ValidationException("catalog_repo_url is required for git content source");
        }
        Path mirrorRoot = resolveCatalogMirrorPath(settingsService.getWorkspaceRoot(), repoUrl);
        Path candidate = mirrorRoot.resolve(sourcePath).normalize();
        if (workspacePort.isDirectory(candidate)) {
            candidate = candidate.resolve(defaultFileName);
        }
        if (!candidate.isAbsolute()) {
            candidate = mirrorRoot.resolve(candidate).normalize();
        }
        if (!candidate.startsWith(mirrorRoot)) {
            throw new ValidationException("source_path points outside local catalog repo: " + sourcePath);
        }
        if (!workspacePort.exists(candidate)) {
            throw new ValidationException("Git content file not found: " + candidate);
        }
        try {
            return workspacePort.readString(candidate, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new ValidationException("Failed to read git content file: " + candidate + " (" + ex.getMessage() + ")");
        }
    }

    private String resolveSourcePath(String sourcePath, String fallbackPath) {
        if (sourcePath != null && !sourcePath.isBlank()) {
            return sourcePath;
        }
        if (fallbackPath == null || fallbackPath.isBlank()) {
            throw new ValidationException("source_path is required");
        }
        return fallbackPath;
    }

    private boolean hasInlineContent(String content) {
        return content != null && !content.isBlank();
    }

    private String requireContent(String content, String fieldName, String canonicalName) {
        if (content == null || content.isBlank()) {
            String target = canonicalName == null || canonicalName.isBlank() ? "catalog entity" : canonicalName;
            throw new ValidationException(fieldName + " is empty for " + target);
        }
        return content;
    }

    private boolean isTeamScope(String scopeRaw) {
        String scope = normalizeScope(scopeRaw);
        return TEAM_SCOPE.equals(scope);
    }

    private String normalizeScope(String scopeRaw) {
        if (scopeRaw == null || scopeRaw.isBlank()) {
            log.warn("Catalog entity has blank scope, fallback to organization");
            return ORGANIZATION_SCOPE;
        }
        String normalized = scopeRaw.trim().toLowerCase(Locale.ROOT);
        if (TEAM_SCOPE.equals(normalized) || ORGANIZATION_SCOPE.equals(normalized)) {
            return normalized;
        }
        throw new ValidationException("scope must be team or organization, got: " + scopeRaw);
    }

    private Path resolveCatalogMirrorPath(String workspaceRoot, String repoUrl) {
        Path root = Paths.get(workspaceRoot).toAbsolutePath().normalize();
        String suffix = Integer.toHexString(repoUrl.toLowerCase(Locale.ROOT).hashCode());
        return root.resolve(".catalog-repo").resolve(suffix);
    }

    private boolean isCodex(SubagentVersion subagentVersion) {
        return subagentVersion.getCodingAgent() != null && "CODEX".equals(subagentVersion.getCodingAgent().name());
    }
}
