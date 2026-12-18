package ru.hgd.sdlc.application.settings;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.skill.SkillPackageService;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.domain.catalog.skill.*;
import ru.hgd.sdlc.domain.catalog.subagent.*;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.catalog.workflow.FlowApprovalStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

@Service
public class CatalogUpsertService {

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private static final List<String> ALLOWED_PLATFORM_CODES = List.of("FRONT", "BACK", "DATA");
    private static final List<String> ALLOWED_SKILL_KINDS = List.of("analysis", "code", "review", "refactor", "qa", "ops", "plan");
    private static final List<String> ALLOWED_FLOW_KINDS = List.of("analysis", "code", "delivery", "full-cycle");

    private final SkillRepository skillRepository;
    private final SubagentRepository subagentRepository;
    private final WorkflowRepository flowVersionRepository;
    private final SkillPackageService skillPackageService;
    private final CatalogValidationService validationService;

    public CatalogUpsertService(
            SkillRepository skillRepository,
            SubagentRepository subagentRepository,
            WorkflowRepository flowVersionRepository,
            SkillPackageService skillPackageService,
            CatalogValidationService validationService
    ) {
        this.skillRepository = skillRepository;
        this.subagentRepository = subagentRepository;
        this.flowVersionRepository = flowVersionRepository;
        this.skillPackageService = skillPackageService;
        this.validationService = validationService;
    }

    void validate(ParsedMetadata metadata, String actorId) {
        switch (metadata.entityType()) {
            case "skill" -> newSkill(metadata, actorId);
            case "subagent" -> newSubagent(metadata, actorId);
            case "flow" -> newFlow(metadata, actorId);
            default -> throw new ValidationException("Unsupported entity_type: " + metadata.entityType());
        }
    }

    @Transactional
    public UpsertOutcome upsertSkill(ParsedMetadata metadata, String actorId) {
        SkillVersion created = newSkill(metadata, actorId);
        var existing = skillRepository.findFirstByCanonicalName(metadata.canonicalName());
        if (existing.isPresent()) {
            if (existing.get().getStatus() == SkillStatus.PUBLISHED && matchesSkill(existing.get(), metadata)) {
                return UpsertOutcome.skippedOne();
            }
            throw conflict(metadata);
        }
        SkillVersion saved = skillRepository.save(created);
        insertSkillFiles(saved, metadata.skillPackageFiles());
        return UpsertOutcome.insertedOne();
    }

    @Transactional
    public UpsertOutcome upsertSubagent(ParsedMetadata metadata, String actorId) {
        SubagentVersion created = newSubagent(metadata, actorId);
        var existing = subagentRepository.findFirstByCanonicalName(metadata.canonicalName());
        if (existing.isPresent()) {
            if (existing.get().getStatus() == SubagentStatus.PUBLISHED
                    && metadata.checksum().equals(normalizeChecksum(existing.get().getChecksum()))
                    && metadata.content().equals(existing.get().getDefinitionContent())) {
                return UpsertOutcome.skippedOne();
            }
            throw conflict(metadata);
        }
        subagentRepository.save(created);
        return UpsertOutcome.insertedOne();
    }

    @Transactional
    public UpsertOutcome upsertFlow(ParsedMetadata metadata, String actorId) {
        FlowVersion created = newFlow(metadata, actorId);
        var existing = flowVersionRepository.findFirstByCanonicalName(metadata.canonicalName());
        if (existing.isPresent()) {
            if (existing.get().getStatus() == FlowStatus.PUBLISHED
                    && metadata.checksum().equals(normalizeChecksum(existing.get().getChecksum()))
                    && metadata.content().equals(existing.get().getFlowYaml())) {
                return UpsertOutcome.skippedOne();
            }
            throw conflict(metadata);
        }
        flowVersionRepository.save(created);
        return UpsertOutcome.insertedOne();
    }

    private SkillVersion newSkill(ParsedMetadata metadata, String actorId) {
        validationService.validateSkill(metadata);
        SkillVersion result = SkillVersion.builder().id(UUID.randomUUID()).build();
        applySkillFields(result, metadata, SkillProvider.from(metadata.require("coding_agent")), actorId);
        return result;
    }

    private SubagentVersion newSubagent(ParsedMetadata metadata, String actorId) {
        validationService.validateSubagent(metadata);
        SubagentVersion result = SubagentVersion.builder().id(UUID.randomUUID()).build();
        applySubagentFields(result, metadata, SubagentProvider.from(metadata.require("coding_agent")), actorId);
        return result;
    }

    private FlowVersion newFlow(ParsedMetadata metadata, String actorId) {
        validationService.validateFlow(metadata);
        Map<String, Object> flowDoc = parseYamlMap(metadata.content(), "Flow yaml is not valid");
        String startNodeId = stringValue(flowDoc.get("start_node_id"));
        if (startNodeId == null || startNodeId.isBlank()) {
            throw new ValidationException("Flow yaml missing start_node_id");
        }
        FlowVersion result = FlowVersion.builder().id(UUID.randomUUID()).build();
        applyFlowFields(result, metadata, startNodeId.trim(), actorId);
        return result;
    }

    private ValidationException conflict(ParsedMetadata metadata) {
        return new ValidationException("Catalog version already exists with different content or is locally edited: "
                + metadata.canonicalName());
    }

    private boolean matchesSkill(SkillVersion existing, ParsedMetadata metadata) {
        if (!metadata.checksum().equals(normalizeChecksum(existing.getChecksum()))) {
            return false;
        }
        List<SkillFileEntity> files = skillRepository.findBySkillVersionIdOrderByPathAsc(existing.getId());
        return files.size() == metadata.skillPackageFiles().size() && metadata.skillPackageFiles().stream()
                .allMatch(incoming -> files.stream().anyMatch(file -> file.getPath().equals(incoming.path())
                        && file.isExecutable() == incoming.executable()
                        && file.getTextContent().equals(incoming.content())));
    }

    private void applySkillFields(SkillVersion target, ParsedMetadata metadata, SkillProvider provider, String actorId) {
        target.setSkillId(metadata.id());
        target.setVersion(metadata.version());
        target.setCanonicalName(metadata.canonicalName());
        target.setStatus(SkillStatus.PUBLISHED);
        target.setName(metadata.displayName());
        target.setDescription(metadata.optional("description") == null ? "" : metadata.optional("description"));
        target.setCodingAgent(provider);
        target.setSkillMarkdown(metadata.content());
        target.setChecksum(metadata.checksum());
        target.setTeamCode(metadata.optional("team_code"));
        target.setPlatformCode(parsePlatformCode(metadata.require("platform_code")));
        target.setTags(metadata.tags());
        target.setSkillKind(parseSkillKind(metadata.optional("skill_kind")));
        target.setScope(parseCatalogScope(metadata.optional("scope"), metadata.id()));
        target.setApprovalStatus(SkillApprovalStatus.PUBLISHED);
        target.setPublicationStatus(ru.hgd.sdlc.domain.publication.PublicationStatus.PUBLISHED);
        target.setApprovedBy(metadata.optional("approved_by"));
        target.setApprovedAt(parseInstant(metadata.optional("approved_at")));
        target.setPublishedAt(parseInstant(metadata.optional("published_at")));
        target.setSourceRef(metadata.optional("source_ref"));
        target.setSourcePath(metadata.sourcePath());
        target.setForkedFrom(metadata.optional("forked_from"));
        target.setForkedBy(metadata.optional("forked_by"));
        target.setLifecycleStatus(parseSkillLifecycle(metadata.optional("lifecycle_status")));
        target.setSavedBy(actorId);
        target.setSavedAt(Instant.now());
    }

    private void applySubagentFields(SubagentVersion target, ParsedMetadata metadata, SubagentProvider provider, String actorId) {
        target.setSubagentId(metadata.id());
        target.setVersion(metadata.version());
        target.setCanonicalName(metadata.canonicalName());
        target.setStatus(SubagentStatus.PUBLISHED);
        target.setName(metadata.displayName());
        target.setDescription(metadata.optional("description") == null ? "" : metadata.optional("description"));
        target.setCodingAgent(provider);
        target.setDefinitionContent(metadata.content());
        target.setChecksum(metadata.checksum());
        target.setTeamCode(metadata.optional("team_code"));
        target.setPlatformCode(parseOptionalPlatformCode(metadata.optional("platform_code")));
        target.setTags(metadata.tags());
        target.setScope(parseCatalogScope(metadata.optional("scope"), metadata.id()));
        target.setApprovalStatus(SubagentApprovalStatus.PUBLISHED);
        target.setApprovedBy(metadata.optional("approved_by"));
        target.setApprovedAt(parseInstant(metadata.optional("approved_at")));
        target.setPublishedAt(parseInstant(metadata.optional("published_at")));
        target.setSourceRef(metadata.optional("source_ref"));
        target.setSourcePath(metadata.sourcePath());
        target.setForkedFrom(metadata.optional("forked_from"));
        target.setForkedBy(metadata.optional("forked_by"));
        target.setLifecycleStatus(parseSubagentLifecycle(metadata.optional("lifecycle_status")));
        target.setPublicationStatus(ru.hgd.sdlc.domain.publication.PublicationStatus.PUBLISHED);
        target.setSavedBy(actorId);
        target.setSavedAt(Instant.now());
    }

    private void applyFlowFields(FlowVersion target, ParsedMetadata metadata, String startNodeId, String actorId) {
        target.setFlowId(metadata.id());
        target.setVersion(metadata.version());
        target.setCanonicalName(metadata.canonicalName());
        target.setStatus(FlowStatus.PUBLISHED);
        target.setTitle(metadata.displayName());
        target.setDescription(metadata.optional("description"));
        target.setStartNodeId(startNodeId);
        target.setCodingAgent(metadata.require("coding_agent"));
        target.setFlowYaml(metadata.content());
        target.setChecksum(withShaPrefix(metadata.checksum()));
        target.setTeamCode(metadata.optional("team_code"));
        target.setPlatformCode(parsePlatformCode(metadata.require("platform_code")));
        target.setTags(metadata.tags());
        target.setFlowKind(parseFlowKind(metadata.optional("flow_kind")));
        target.setRiskLevel(metadata.optional("risk_level"));
        target.setScope(parseCatalogScope(metadata.optional("scope"), metadata.id()));
        target.setApprovalStatus(FlowApprovalStatus.PUBLISHED);
        target.setPublicationStatus(ru.hgd.sdlc.domain.publication.PublicationStatus.PUBLISHED);
        target.setApprovedBy(metadata.optional("approved_by"));
        target.setApprovedAt(parseInstant(metadata.optional("approved_at")));
        target.setPublishedAt(parseInstant(metadata.optional("published_at")));
        target.setSourceRef(metadata.optional("source_ref"));
        target.setSourcePath(metadata.sourcePath());
        target.setForkedFrom(metadata.optional("forked_from"));
        target.setForkedBy(metadata.optional("forked_by"));
        target.setLifecycleStatus(parseFlowLifecycle(metadata.optional("lifecycle_status")));
        target.setSavedBy(actorId);
        target.setSavedAt(Instant.now());
    }

    private void insertSkillFiles(SkillVersion skillVersion, List<ParsedSkillPackageFile> files) {
        List<ParsedSkillPackageFile> effectiveFiles = files == null ? List.of() : files;
        if (effectiveFiles.isEmpty()) {
            String markdown = skillPackageService.normalizeText(skillVersion.getSkillMarkdown());
            effectiveFiles = List.of(new ParsedSkillPackageFile(
                    "SKILL.md",
                    SkillFileRole.INSTRUCTION,
                    "text/markdown",
                    false,
                    markdown,
                    markdown.getBytes(StandardCharsets.UTF_8).length
            ));
        }
        skillRepository.flush();
        Instant now = Instant.now();
        List<SkillFileEntity> entities = effectiveFiles.stream()
                .map(file -> SkillFileEntity.builder()
                        .id(UUID.randomUUID())
                        .skillVersionId(skillVersion.getId())
                        .path(file.path())
                        .role(file.role())
                        .mediaType(file.mediaType())
                        .executable(file.executable())
                        .textContent(skillPackageService.normalizeText(file.content()))
                        .sizeBytes(skillPackageService.normalizeText(file.content()).getBytes(StandardCharsets.UTF_8).length)
                        .createdAt(now)
                        .updatedAt(now)
                        .build())
                .toList();
        skillRepository.saveAll(entities);
    }

    // ---- Field parsers ----

    private SkillLifecycleStatus parseSkillLifecycle(String value) {
        if (value == null || value.isBlank()) {
            return SkillLifecycleStatus.ACTIVE;
        }
        return SkillLifecycleStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
    }

    private SubagentLifecycleStatus parseSubagentLifecycle(String value) {
        if (value == null || value.isBlank()) {
            return SubagentLifecycleStatus.ACTIVE;
        }
        return SubagentLifecycleStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
    }

    private FlowLifecycleStatus parseFlowLifecycle(String value) {
        if (value == null || value.isBlank()) {
            return FlowLifecycleStatus.ACTIVE;
        }
        return FlowLifecycleStatus.valueOf(value.trim().toUpperCase(Locale.ROOT));
    }

    private String parsePlatformCode(String value) {
        String normalized = normalizeOptional(value);
        if (normalized == null) {
            throw new ValidationException("metadata field is required: platform_code");
        }
        String platformCode = normalized.toUpperCase(Locale.ROOT);
        if (!ALLOWED_PLATFORM_CODES.contains(platformCode)) {
            throw new ValidationException("Unsupported platform_code: " + value);
        }
        return platformCode;
    }

    private String parseOptionalPlatformCode(String value) {
        String normalized = normalizeOptional(value);
        if (normalized == null) {
            return null;
        }
        return parsePlatformCode(normalized);
    }

    private String parseSkillKind(String value) {
        return parseKind(value, ALLOWED_SKILL_KINDS, "skill_kind");
    }

    private String parseFlowKind(String value) {
        return parseKind(value, ALLOWED_FLOW_KINDS, "flow_kind");
    }

    private String parseKind(String value, List<String> allowed, String fieldName) {
        String normalized = normalizeOptional(value);
        if (normalized == null) {
            return null;
        }
        String kind = normalized.toLowerCase(Locale.ROOT).replace(' ', '-');
        if (!allowed.contains(kind)) {
            throw new ValidationException("Unsupported " + fieldName + ": " + value);
        }
        return kind;
    }

    private Instant parseInstant(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return Instant.parse(value.trim());
    }

    private String parseCatalogScope(String rawScope, String entityId) {
        String normalized = normalizeOptional(rawScope);
        if (normalized != null) {
            String value = normalized.toLowerCase(Locale.ROOT);
            if ("team".equals(value) || "organization".equals(value)) {
                return value;
            }
        }
        if (entityId != null && entityId.startsWith("team-")) {
            return "team";
        }
        return "organization";
    }

    private String normalizeOptional(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isBlank() ? null : trimmed;
    }

    private String withShaPrefix(String checksumWithoutPrefix) {
        return "sha256:" + checksumWithoutPrefix;
    }

    private String normalizeChecksum(String rawChecksum) {
        if (rawChecksum == null || rawChecksum.isBlank()) {
            return null;
        }
        String value = rawChecksum.trim();
        if (value.startsWith("sha256:")) {
            value = value.substring("sha256:".length());
        }
        return value.toLowerCase(Locale.ROOT);
    }

    private Map<String, Object> parseYamlMap(String yaml, String errorMessage) {
        try {
            return YAML.readValue(yaml, MAP_TYPE);
        } catch (IOException ex) {
            throw new ValidationException(errorMessage + ": " + ex.getMessage());
        }
    }

    private String stringValue(Object value) {
        if (value == null) {
            return null;
        }
        return String.valueOf(value);
    }

    private List<String> parseStringList(Object rawValue) {
        if (rawValue == null) {
            return List.of();
        }
        if (rawValue instanceof List<?> list) {
            List<String> out = new ArrayList<>();
            for (Object item : list) {
                String value = stringValue(item);
                if (value != null && !value.isBlank()) {
                    out.add(value.trim());
                }
            }
            return out;
        }
        String value = stringValue(rawValue);
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return List.of(value.trim());
    }
}
