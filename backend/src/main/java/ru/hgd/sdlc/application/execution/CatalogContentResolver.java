package ru.hgd.sdlc.application.execution;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.catalog.rule.RuleVersion;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;

@Component
public class CatalogContentResolver {
    private static final Logger log = LoggerFactory.getLogger(CatalogContentResolver.class);
    private static final String TEAM_SCOPE = "team";
    private static final String ORGANIZATION_SCOPE = "organization";

    private final SettingsService settingsService;
    private final WorkspacePort workspacePort;

    public CatalogContentResolver(SettingsService settingsService, WorkspacePort workspacePort) {
        this.settingsService = settingsService;
        this.workspacePort = workspacePort;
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

    public String resolveRuleMarkdown(RuleVersion ruleVersion) {
        if (ruleVersion == null) {
            throw new ValidationException("Rule version is required");
        }
        if (isTeamScope(ruleVersion.getScope())) {
            return requireContent(ruleVersion.getRuleMarkdown(), "rule_markdown", ruleVersion.getCanonicalName());
        }
        if (hasInlineContent(ruleVersion.getRuleMarkdown())) {
            return ruleVersion.getRuleMarkdown();
        }
        String fallbackPath = "rules/" + ruleVersion.getRuleId() + "/" + ruleVersion.getVersion();
        return readFromMirror(resolveSourcePath(ruleVersion.getSourcePath(), fallbackPath), "RULE.md");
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
