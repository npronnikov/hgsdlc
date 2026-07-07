package ru.hgd.sdlc.application.publication;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.domain.catalog.rule.RuleVersion;
import ru.hgd.sdlc.domain.catalog.skill.SkillFileEntity;
import ru.hgd.sdlc.domain.catalog.skill.SkillFileRole;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentVersion;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;
import ru.hgd.sdlc.domain.catalog.skill.SkillVersion;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

@Component
public class CatalogYamlWriter {

    private static final String DEFAULT_CODING_AGENT = "gigacode";

    private final SkillRepository skillRepository;
    private final SkillPackageService skillPackageService;

    public CatalogYamlWriter(SkillRepository skillRepository, SkillPackageService skillPackageService) {
        this.skillRepository = skillRepository;
        this.skillPackageService = skillPackageService;
    }

    public void writeSkillFiles(Path repoPath, String sourceDir, SkillVersion skill, String baseBranch) throws IOException {
        Path dir = repoPath.resolve(sourceDir);
        Files.createDirectories(dir);
        List<SkillFileEntity> files = skillRepository.findBySkillVersionIdOrderByPathAsc(skill.getId());
        if (files.isEmpty()) {
            String markdown = skillPackageService.normalizeText(skill.getSkillMarkdown());
            files = List.of(SkillFileEntity.builder()
                    .id(skill.getId())
                    .skillVersionId(skill.getId())
                    .path("SKILL.md")
                    .role(SkillFileRole.INSTRUCTION)
                    .mediaType("text/markdown")
                    .executable(false)
                    .textContent(markdown)
                    .sizeBytes(markdown.getBytes(StandardCharsets.UTF_8).length)
                    .createdAt(skill.getSavedAt())
                    .updatedAt(skill.getSavedAt())
                    .build());
        }

        for (SkillFileEntity file : files) {
            Path filePath = dir.resolve(file.getPath()).normalize();
            if (!filePath.startsWith(dir)) {
                throw new ValidationException("Skill package path escapes source directory: " + file.getPath());
            }
            Files.createDirectories(filePath.getParent());
            Files.writeString(filePath, skillPackageService.normalizeText(file.getTextContent()), StandardCharsets.UTF_8);
        }

        List<SkillPackageService.PreparedSkillFile> preparedFiles = files.stream()
                .map(file -> new SkillPackageService.PreparedSkillFile(
                        file.getPath(),
                        file.getRole(),
                        file.getMediaType(),
                        file.isExecutable(),
                        skillPackageService.normalizeText(file.getTextContent()),
                        file.getSizeBytes()
                ))
                .toList();
        String checksum = skill.getChecksum();
        if (checksum == null || checksum.isBlank()) {
            checksum = skillPackageService.computePackageChecksum(preparedFiles);
        }

        StringBuilder metadata = new StringBuilder();
        metadata.append("entity_type: skill\n");
        metadata.append("id: ").append(skill.getSkillId()).append('\n');
        metadata.append("version: ").append(toYamlString(skill.getVersion())).append('\n');
        metadata.append("canonical_name: ").append(skill.getCanonicalName()).append('\n');
        metadata.append("display_name: ").append(toYamlString(skill.getName())).append('\n');
        metadata.append("description: ").append(toYamlString(skill.getDescription())).append('\n');
        metadata.append("coding_agent: ").append(skill.getCodingAgent() == null ? DEFAULT_CODING_AGENT : skill.getCodingAgent().name().toLowerCase(Locale.ROOT)).append('\n');
        metadata.append("team_code: ").append(toYamlString(skill.getTeamCode())).append('\n');
        metadata.append("platform_code: ").append(toYamlString(skill.getPlatformCode())).append('\n');
        metadata.append("tags: ").append(toYamlInlineList(skill.getTags())).append('\n');
        metadata.append("skill_kind: ").append(toYamlString(skill.getSkillKind())).append('\n');
        metadata.append("scope: ").append(toYamlString(skill.getScope())).append('\n');
        metadata.append("approved_by: ").append(toYamlString(skill.getApprovedBy())).append('\n');
        metadata.append("approved_at: ").append(toYamlInstant(skill.getApprovedAt())).append('\n');
        metadata.append("published_at: ").append(toYamlInstant(skill.getPublishedAt())).append('\n');
        metadata.append("source_ref: ").append(toYamlString(baseBranch)).append('\n');
        metadata.append("source_path: ").append(toYamlString(sourceDir)).append('\n');
        metadata.append("lifecycle_status: ").append(toYamlLowerName(skill.getLifecycleStatus())).append('\n');
        metadata.append("forked_from: ").append(toYamlString(skill.getForkedFrom())).append('\n');
        metadata.append("forked_by: ").append(toYamlString(skill.getForkedBy())).append('\n');
        metadata.append("checksum: ").append(toYamlString(checksum)).append('\n');
        Files.writeString(dir.resolve("metadata.yaml"), metadata.toString(), StandardCharsets.UTF_8);
    }

    public void writeSubagentFiles(Path repoPath, String sourceDir, SubagentVersion subagent, String baseBranch) throws IOException {
        Path dir = repoPath.resolve(sourceDir);
        Files.createDirectories(dir);
        String fileName = isCodex(subagent) ? subagent.getSubagentId() + ".toml" : subagent.getSubagentId() + ".md";
        String definition = normalizeText(subagent.getDefinitionContent());
        Files.writeString(dir.resolve(fileName), definition, StandardCharsets.UTF_8);

        String checksum = subagent.getChecksum();
        if (checksum == null || checksum.isBlank()) {
            checksum = ChecksumUtil.sha256(definition);
        }

        StringBuilder metadata = new StringBuilder();
        metadata.append("entity_type: subagent\n");
        metadata.append("id: ").append(subagent.getSubagentId()).append('\n');
        metadata.append("version: ").append(toYamlString(subagent.getVersion())).append('\n');
        metadata.append("canonical_name: ").append(subagent.getCanonicalName()).append('\n');
        metadata.append("display_name: ").append(toYamlString(subagent.getName())).append('\n');
        metadata.append("description: ").append(toYamlString(subagent.getDescription())).append('\n');
        metadata.append("coding_agent: ").append(subagent.getCodingAgent() == null ? DEFAULT_CODING_AGENT : subagent.getCodingAgent().name().toLowerCase(Locale.ROOT)).append('\n');
        metadata.append("team_code: ").append(toYamlString(subagent.getTeamCode())).append('\n');
        metadata.append("platform_code: ").append(toYamlString(subagent.getPlatformCode())).append('\n');
        metadata.append("tags: ").append(toYamlInlineList(subagent.getTags())).append('\n');
        metadata.append("scope: ").append(toYamlString(subagent.getScope())).append('\n');
        metadata.append("approved_by: ").append(toYamlString(subagent.getApprovedBy())).append('\n');
        metadata.append("approved_at: ").append(toYamlInstant(subagent.getApprovedAt())).append('\n');
        metadata.append("published_at: ").append(toYamlInstant(subagent.getPublishedAt())).append('\n');
        metadata.append("source_ref: ").append(toYamlString(baseBranch)).append('\n');
        metadata.append("source_path: ").append(toYamlString(sourceDir)).append('\n');
        metadata.append("definition_file: ").append(toYamlString(fileName)).append('\n');
        metadata.append("lifecycle_status: ").append(toYamlLowerName(subagent.getLifecycleStatus())).append('\n');
        metadata.append("forked_from: ").append(toYamlString(subagent.getForkedFrom())).append('\n');
        metadata.append("forked_by: ").append(toYamlString(subagent.getForkedBy())).append('\n');
        metadata.append("checksum: ").append(toYamlString(checksum)).append('\n');
        Files.writeString(dir.resolve("metadata.yaml"), metadata.toString(), StandardCharsets.UTF_8);
    }

    public void writeRuleFiles(Path repoPath, String sourceDir, RuleVersion rule, String baseBranch) throws IOException {
        Path dir = repoPath.resolve(sourceDir);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("RULE.md"), rule.getRuleMarkdown(), StandardCharsets.UTF_8);

        String checksum = ChecksumUtil.sha256(rule.getRuleMarkdown());
        String metadata = String.join("\n",
                "entity_type: rule",
                "id: " + rule.getRuleId(),
                "version: " + toYamlString(rule.getVersion()),
                "canonical_name: " + rule.getCanonicalName(),
                "display_name: " + toYamlString(rule.getTitle()),
                "description: " + toYamlString(rule.getDescription()),
                "coding_agent: " + (rule.getCodingAgent() == null ? DEFAULT_CODING_AGENT : rule.getCodingAgent().name().toLowerCase(Locale.ROOT)),
                "team_code: " + toYamlString(rule.getTeamCode()),
                "platform_code: " + toYamlString(rule.getPlatformCode()),
                "tags: " + toYamlInlineList(rule.getTags()),
                "rule_kind: " + toYamlString(rule.getRuleKind()),
                "scope: " + toYamlString(rule.getScope()),
                "approved_by: " + toYamlString(rule.getApprovedBy()),
                "approved_at: " + toYamlInstant(rule.getApprovedAt()),
                "published_at: " + toYamlInstant(rule.getPublishedAt()),
                "source_ref: " + toYamlString(baseBranch),
                "source_path: " + toYamlString(sourceDir),
                "lifecycle_status: " + toYamlLowerName(rule.getLifecycleStatus()),
                "forked_from: " + toYamlString(rule.getForkedFrom()),
                "forked_by: " + toYamlString(rule.getForkedBy()),
                "checksum: " + toYamlString(checksum),
                "");
        Files.writeString(dir.resolve("metadata.yaml"), metadata, StandardCharsets.UTF_8);
    }

    public void writeFlowFiles(Path repoPath, String sourceDir, FlowVersion flow, String baseBranch) throws IOException {
        Path dir = repoPath.resolve(sourceDir);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("FLOW.yaml"), flow.getFlowYaml(), StandardCharsets.UTF_8);

        String checksum = ChecksumUtil.sha256(flow.getFlowYaml());
        String metadata = String.join("\n",
                "entity_type: flow",
                "id: " + flow.getFlowId(),
                "version: " + toYamlString(flow.getVersion()),
                "canonical_name: " + flow.getCanonicalName(),
                "display_name: " + toYamlString(flow.getTitle()),
                "description: " + toYamlString(flow.getDescription()),
                "coding_agent: " + toYamlString(flow.getCodingAgent()),
                "team_code: " + toYamlString(flow.getTeamCode()),
                "platform_code: " + toYamlString(flow.getPlatformCode()),
                "tags: " + toYamlInlineList(flow.getTags()),
                "flow_kind: " + toYamlString(flow.getFlowKind()),
                "risk_level: " + toYamlString(flow.getRiskLevel()),
                "scope: " + toYamlString(flow.getScope()),
                "approved_by: " + toYamlString(flow.getApprovedBy()),
                "approved_at: " + toYamlInstant(flow.getApprovedAt()),
                "published_at: " + toYamlInstant(flow.getPublishedAt()),
                "source_ref: " + toYamlString(baseBranch),
                "source_path: " + toYamlString(sourceDir),
                "lifecycle_status: " + toYamlLowerName(flow.getLifecycleStatus()),
                "forked_from: " + toYamlString(flow.getForkedFrom()),
                "forked_by: " + toYamlString(flow.getForkedBy()),
                "checksum: " + toYamlString(checksum),
                "");
        Files.writeString(dir.resolve("metadata.yaml"), metadata, StandardCharsets.UTF_8);
    }

    private String toYamlString(String value) {
        if (value == null || value.isBlank()) {
            return "''";
        }
        return "\"" + value.replace("\"", "\\\"") + "\"";
    }

    private boolean isCodex(SubagentVersion subagent) {
        return subagent != null
                && subagent.getCodingAgent() != null
                && "CODEX".equals(subagent.getCodingAgent().name());
    }

    private String normalizeText(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\r\n", "\n").replace('\r', '\n');
    }

    private String toYamlInstant(Instant value) {
        if (value == null) {
            return "''";
        }
        return toYamlString(value.toString());
    }

    private String toYamlLowerName(Enum<?> value) {
        if (value == null) {
            return "''";
        }
        return value.name().toLowerCase(Locale.ROOT);
    }

    private String toYamlInlineList(List<String> values) {
        if (values == null || values.isEmpty()) {
            return "[]";
        }
        String joined = values.stream()
                .filter(item -> item != null && !item.isBlank())
                .map(this::toYamlString)
                .reduce((a, b) -> a + ", " + b)
                .orElse("");
        if (joined.isBlank()) {
            return "[]";
        }
        return "[" + joined + "]";
    }
}
