package ru.hgd.sdlc.application.catalog.rule;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.rule.command.DeleteRuleDraftCommand;
import ru.hgd.sdlc.application.catalog.rule.command.RequestRuleDeprecationCommand;
import ru.hgd.sdlc.application.catalog.rule.command.SaveRuleCommand;
import ru.hgd.sdlc.application.catalog.rule.port.in.RuleCommandUseCase;
import ru.hgd.sdlc.application.catalog.rule.port.in.RuleQueryUseCase;
import ru.hgd.sdlc.application.catalog.rule.port.out.RuleRepository;
import ru.hgd.sdlc.application.catalog.rule.query.RuleCatalogQuery;
import ru.hgd.sdlc.application.catalog.rule.result.RuleCatalogPageResult;
import ru.hgd.sdlc.application.catalog.rule.result.RuleResult;
import ru.hgd.sdlc.application.catalog.rule.result.RuleSummaryResult;
import ru.hgd.sdlc.application.publication.PublicationService;
import ru.hgd.sdlc.application.shared.content.MarkdownFrontmatterParser;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.rule.*;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.domain.shared.util.InstantUuidCursor;

import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

@Service
public class RuleService implements RuleQueryUseCase, RuleCommandUseCase {
    private static final String INITIAL_VERSION = "0.1";
    private static final Pattern RULE_ID_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9-_]*$");
    private static final String TEAM_SCOPE = "team";
    private static final String ORGANIZATION_SCOPE = "organization";
    private static final String TEAM_ID_PREFIX = "team-";
    private static final List<String> ALLOWED_RULE_KINDS = List.of("architecture", "coding-style", "security");
    private static final List<String> ALLOWED_PLATFORM_CODES = List.of("FRONT", "BACK", "DATA");

    private final RuleRepository repository;
    private final MarkdownFrontmatterParser frontmatterParser;
    private final RuleTemplateService templateService;
    private final PublicationService publicationService;

    public RuleService(
            RuleRepository repository,
            RuleTemplateService templateService,
            PublicationService publicationService
    ) {
        this.repository = repository;
        this.frontmatterParser = new MarkdownFrontmatterParser();
        this.templateService = templateService;
        this.publicationService = publicationService;
    }

    @Transactional(readOnly = true)
    public List<RuleSummaryResult> listLatest() {
        List<RuleVersion> all = repository.findAllByOrderBySavedAtDesc();
        Map<String, RuleVersion> latestPublished = new LinkedHashMap<>();
        Map<String, RuleVersion> latestDraft = new LinkedHashMap<>();
        for (RuleVersion version : all) {
            if (version.getStatus() == RuleStatus.PUBLISHED) {
                latestPublished.putIfAbsent(version.getRuleId(), version);
            } else {
                latestDraft.putIfAbsent(version.getRuleId(), version);
            }
        }
        Map<String, RuleVersion> latestByRule = new LinkedHashMap<>();
        for (RuleVersion version : all) {
            if (latestByRule.containsKey(version.getRuleId())) {
                continue;
            }
            RuleVersion published = latestPublished.get(version.getRuleId());
            latestByRule.put(version.getRuleId(), published != null ? published : latestDraft.get(version.getRuleId()));
        }
        return new ArrayList<>(latestByRule.values()).stream()
                .map(RuleSummaryResult::new)
                .toList();
    }

    @Transactional(readOnly = true)
    public RuleCatalogPageResult queryLatestForCatalog(RuleCatalogQuery query) {
        int effectiveLimit = clampLimit(query.limit());
        InstantUuidCursor.Parsed parsedCursor = InstantUuidCursor.decode(query.cursor(), "cursor");
        List<RuleVersion> rows = repository.queryLatestForCatalog(
                normalizeFilter(query.search()),
                normalizeEnumFilter(query.codingAgent()),
                normalizeEnumFilter(query.status()),
                normalizeFilter(query.teamCode()),
                normalizeFilter(query.platformCode()),
                normalizeKindFilter(query.ruleKind()),
                normalizeFilter(query.scope()),
                normalizeEnumFilter(query.lifecycleStatus()),
                normalizeFilter(query.tag()),
                normalizeFilter(query.version()),
                query.hasDescription(),
                parsedCursor == null ? null : parsedCursor.savedAt(),
                parsedCursor == null ? null : parsedCursor.id(),
                effectiveLimit + 1
        );
        boolean hasMore = rows.size() > effectiveLimit;
        List<RuleVersion> page = hasMore ? rows.subList(0, effectiveLimit) : rows;
        String nextCursor = null;
        if (hasMore && !page.isEmpty()) {
            RuleVersion last = page.get(page.size() - 1);
            nextCursor = InstantUuidCursor.encode(last.getSavedAt(), last.getId());
        }
        return new RuleCatalogPageResult(page.stream().map(RuleSummaryResult::new).toList(), nextCursor, hasMore);
    }

    @Transactional(readOnly = true)
    public RuleResult getLatest(String ruleId) {
        RuleVersion version = repository.findFirstByRuleIdAndStatusOrderBySavedAtDesc(ruleId, RuleStatus.PUBLISHED)
                .or(() -> repository.findFirstByRuleIdAndStatusOrderBySavedAtDesc(ruleId, RuleStatus.DRAFT))
                .orElseThrow(() -> new NotFoundException("Rule not found: " + ruleId));
        return new RuleResult(version);
    }

    @Transactional(readOnly = true)
    public List<RuleSummaryResult> getVersions(String ruleId) {
        List<RuleVersion> versions = repository.findByRuleIdOrderBySavedAtDesc(ruleId);
        if (versions.isEmpty()) {
            throw new NotFoundException("Rule not found: " + ruleId);
        }
        return versions.stream().map(RuleSummaryResult::new).toList();
    }

    @Transactional(readOnly = true)
    public RuleResult getVersion(String ruleId, String version) {
        RuleVersion found = repository.findFirstByRuleIdAndVersionOrderBySavedAtDesc(ruleId, version)
                .orElseThrow(() -> new NotFoundException("Rule version not found: " + ruleId + "@" + version));
        return new RuleResult(found);
    }

    @Transactional
    public void deleteDraft(DeleteRuleDraftCommand command) {
        String ruleId = command.ruleId();
        String version = command.version();
        User user = command.user();
        if (user == null || user.getUsername() == null || user.getUsername().isBlank()) {
            throw new ValidationException("Authenticated user is required");
        }
        RuleVersion entity = repository.findFirstByRuleIdAndVersionOrderBySavedAtDesc(ruleId, version)
                .orElseThrow(() -> new NotFoundException("Rule version not found: " + ruleId + "@" + version));
        if (entity.getStatus() != RuleStatus.DRAFT) {
            throw new ValidationException("Only draft rule version can be deleted");
        }
        ensureDraftIsEditable(entity);
        repository.delete(entity);
    }

    @Transactional
    public RuleResult requestDeprecation(RequestRuleDeprecationCommand command) {
        String ruleId = command.ruleId();
        User user = command.user();
        resolveSavedBy(user);
        RuleVersion published = repository.findFirstByRuleIdAndStatusOrderBySavedAtDesc(ruleId, RuleStatus.PUBLISHED)
                .orElseThrow(() -> new NotFoundException("Published rule not found: " + ruleId));
        if (!isActiveLifecycle(published.getLifecycleStatus())) {
            throw new ValidationException("Only active published rule can be deprecated");
        }
        int[] parsedVersion = parseVersionSafe(published.getVersion());
        if (parsedVersion == null) {
            throw new ValidationException("Invalid version: " + published.getVersion());
        }
        List<RuleVersion> allVersions = repository.findByRuleIdOrderBySavedAtDesc(ruleId);
        List<RuleVersion> draftVersions = allVersions.stream()
                .filter((version) -> version.getStatus() == RuleStatus.DRAFT)
                .toList();
        RuleVersion existingDraft = findDraftForMajor(draftVersions, parsedVersion[0]);
        long resourceVersion = existingDraft == null ? 0L : existingDraft.getResourceVersion();
        SaveRuleCommand saveRuleCommand = new SaveRuleCommand(
                ruleId,
                published.getTitle(),
                published.getDescription(),
                published.getRuleId(),
                toApiCodingAgent(published.getCodingAgent()),
                published.getTeamCode(),
                published.getPlatformCode(),
                published.getTags(),
                published.getRuleKind(),
                published.getScope() == null ? ORGANIZATION_SCOPE : published.getScope(),
                "deprecated",
                published.getForkedFrom(),
                published.getForkedBy(),
                published.getSourceRef(),
                published.getSourcePath(),
                published.getRuleMarkdown(),
                true,
                false,
                published.getVersion(),
                resourceVersion,
                user
        );
        return save(saveRuleCommand);
    }

    @Transactional
    public RuleResult save(SaveRuleCommand command) {
        if (command == null) {
            throw new ValidationException("Request body is required");
        }
        if (command.ruleMarkdown() == null || command.ruleMarkdown().isBlank()) {
            throw new ValidationException("rule_markdown is required");
        }
        if (command.resourceVersion() == null) {
            throw new ValidationException("resource_version is required");
        }
        if (command.title() == null || command.title().isBlank()) {
            throw new ValidationException("title is required");
        }
        if (command.description() == null || command.description().isBlank()) {
            throw new ValidationException("description is required");
        }
        if (command.platformCode() == null || command.platformCode().isBlank()) {
            throw new ValidationException("platform_code is required");
        }
        if (command.payloadRuleId() == null || command.payloadRuleId().isBlank()) {
            throw new ValidationException("rule_id is required");
        }
        if (!RULE_ID_PATTERN.matcher(command.payloadRuleId()).matches()) {
            throw new ValidationException("rule_id has invalid format");
        }
        if (!command.ruleId().equals(command.payloadRuleId())) {
            throw new ValidationException("Path ruleId does not match request rule_id");
        }
        String scope = parseScope(command.scope());
        validateIdForScope(command.ruleId(), scope, "rule_id");
        RuleProvider codingAgent = parseCodingAgent(command.codingAgent());
        boolean publish = Boolean.TRUE.equals(command.publish());
        boolean release = Boolean.TRUE.equals(command.release());
        boolean publishNow = false;
        boolean requestPublish = publish;
        String ruleKind = parseRuleKind(command.ruleKind());
        if (codingAgent == null) {
            throw new ValidationException("coding_agent is required");
        }
        MarkdownFrontmatterParser.ParsedMarkdown parsed = null;
        if (publish) {
            parsed = frontmatterParser.parse(command.ruleMarkdown());
            validateCodingAgentFrontmatter(codingAgent, parsed.frontmatter());
        }

        List<RuleVersion> allVersions = repository.findByRuleIdOrderBySavedAtDesc(command.ruleId());
        List<RuleVersion> publishedVersions = allVersions.stream()
                .filter((version) -> version.getStatus() == RuleStatus.PUBLISHED)
                .toList();
        List<RuleVersion> draftVersions = allVersions.stream()
                .filter((version) -> version.getStatus() == RuleStatus.DRAFT)
                .toList();
        int baseMajor = resolveBaseMajor(command.baseVersion(), publishedVersions);
        RuleVersion existingDraft = findDraftForMajor(draftVersions, baseMajor);
        Integer maxPublishedMajor = findMaxPublishedMajor(publishedVersions);
        Integer maxMinorForMajor = findMaxPublishedMinorForMajor(publishedVersions, baseMajor);
        if (existingDraft != null) {
            ensureDraftIsEditable(existingDraft);
            if (existingDraft.getResourceVersion() != command.resourceVersion()) {
                throw new ConflictException("resource_version mismatch for draft");
            }
        } else if (command.resourceVersion() != 0L) {
            throw new ConflictException("resource_version mismatch for draft");
        }

        String version = publish
                ? resolvePublishVersion(existingDraft, maxMinorForMajor, maxPublishedMajor, release, baseMajor)
                : resolveDraftVersion(existingDraft, maxMinorForMajor, baseMajor, publishedVersions.isEmpty());
        String canonicalName = command.ruleId() + "@" + version;
        String updatedMarkdown = command.ruleMarkdown();

        boolean bumpDraftBeforeInsert = publishNow
                && existingDraft != null
                && existingDraft.getVersion().equals(version);
        if (bumpDraftBeforeInsert) {
            bumpDraftVersion(existingDraft, version);
        }

        RuleVersion entity;
        boolean useExistingDraft = existingDraft != null && (!publish || !release);
        if (useExistingDraft) {
            entity = existingDraft;
        } else {
            entity = new RuleVersion();
            entity.setId(UUID.randomUUID());
            entity.setResourceVersion(0L);
        }

        entity.setRuleId(command.ruleId());
        entity.setVersion(version);
        entity.setCanonicalName(canonicalName);
        RuleStatus persistedStatus;
        RuleApprovalStatus approvalStatus;
        Instant now = Instant.now();
        if (publishNow) {
            persistedStatus = RuleStatus.PUBLISHED;
            approvalStatus = RuleApprovalStatus.PUBLISHED;
            entity.setApprovedBy(resolveSavedBy(command.user()));
            entity.setApprovedAt(now);
            entity.setPublishedAt(now);
        } else if (requestPublish) {
            persistedStatus = RuleStatus.DRAFT;
            approvalStatus = RuleApprovalStatus.PENDING_APPROVAL;
        } else {
            persistedStatus = RuleStatus.DRAFT;
            approvalStatus = RuleApprovalStatus.DRAFT;
        }
        entity.setStatus(persistedStatus);
        entity.setApprovalStatus(approvalStatus);
        entity.setTitle(command.title().trim());
        entity.setDescription(command.description() == null ? null : command.description().trim());
        entity.setCodingAgent(codingAgent);
        entity.setRuleMarkdown(updatedMarkdown);
        entity.setChecksum(publishNow ? ChecksumUtil.sha256(updatedMarkdown) : null);
        entity.setTeamCode(normalizeOptional(command.teamCode()));
        entity.setPlatformCode(normalizePlatformCode(command.platformCode()));
        entity.setTags(normalizeTags(command.tags()));
        entity.setRuleKind(ruleKind);
        entity.setScope(scope);
        if (TEAM_SCOPE.equals(scope)) {
            entity.setForkedFrom(normalizeOptional(command.forkedFrom()));
            entity.setForkedBy(resolveForkedBy(command.user(), command.forkedBy()));
        } else {
            entity.setForkedFrom(null);
            entity.setForkedBy(null);
        }
        entity.setApprovedBy(publishNow ? entity.getApprovedBy() : null);
        entity.setApprovedAt(publishNow ? entity.getApprovedAt() : null);
        entity.setPublishedAt(publishNow ? entity.getPublishedAt() : null);
        entity.setSourceRef(normalizeOptional(command.sourceRef()));
        entity.setSourcePath(normalizeOptional(command.sourcePath()));
        entity.setLifecycleStatus(parseLifecycleStatus(command.lifecycleStatus()));
        if (requestPublish) {
            entity.setPublicationStatus(PublicationStatus.PENDING_APPROVAL);
            entity.setLastPublishError(null);
            entity.setPublishedPrUrl(null);
            entity.setPublishedCommitSha(null);
        } else if (entity.getPublicationStatus() == null) {
            entity.setPublicationStatus(PublicationStatus.DRAFT);
        }
        entity.setSavedBy(resolveSavedBy(command.user()));
        entity.setSavedAt(now);

        RuleVersion saved = repository.save(entity);
        if (requestPublish) {
            publicationService.upsertRuleRequest(saved, resolveSavedBy(command.user()));
        }

        if (publishNow && existingDraft != null && !bumpDraftBeforeInsert) {
            bumpDraftVersion(existingDraft, version);
        }

        return new RuleResult(saved);
    }

    private String resolveDraftVersion(
            RuleVersion existingDraft,
            Integer maxMinorForMajor,
            int baseMajor,
            boolean publishedEmpty
    ) {
        if (existingDraft != null) {
            return existingDraft.getVersion();
        }
        if (maxMinorForMajor != null) {
            return baseMajor + "." + (maxMinorForMajor + 1);
        }
        if (publishedEmpty && baseMajor == parseVersion(INITIAL_VERSION)[0]) {
            return INITIAL_VERSION;
        }
        return baseMajor + ".0";
    }

    private String resolvePublishVersion(
            RuleVersion existingDraft,
            Integer maxMinorForMajor,
            Integer maxPublishedMajor,
            boolean release,
            int baseMajor
    ) {
        if (release) {
            int nextMajor = maxPublishedMajor == null ? 1 : maxPublishedMajor + 1;
            return nextMajor + ".0";
        }
        if (existingDraft != null) {
            return existingDraft.getVersion();
        }
        if (maxMinorForMajor != null) {
            return baseMajor + "." + (maxMinorForMajor + 1);
        }
        if (maxPublishedMajor == null && baseMajor == parseVersion(INITIAL_VERSION)[0]) {
            return INITIAL_VERSION;
        }
        return baseMajor + ".0";
    }

    private void bumpDraftVersion(RuleVersion draft, String publishedVersion) {
        String nextDraftVersion = nextMinor(publishedVersion);
        draft.setVersion(nextDraftVersion);
        draft.setCanonicalName(draft.getRuleId() + "@" + nextDraftVersion);
        draft.setChecksum(null);
        repository.saveAndFlush(draft);
    }

    private void ensureDraftIsEditable(RuleVersion draft) {
        PublicationStatus publicationStatus = draft.getPublicationStatus();
        if (publicationStatus == PublicationStatus.PENDING_APPROVAL
                || publicationStatus == PublicationStatus.APPROVED
                || publicationStatus == PublicationStatus.PUBLISHING
                || publicationStatus == PublicationStatus.PUBLISHED) {
            throw new ValidationException("Rule draft is locked after publication request");
        }
    }

    private int resolveBaseMajor(String baseVersion, List<RuleVersion> publishedVersions) {
        if (baseVersion != null && !baseVersion.isBlank()) {
            int[] parsed = parseVersionSafe(baseVersion);
            if (parsed != null) {
                return parsed[0];
            }
        }
        Integer maxMajor = findMaxPublishedMajor(publishedVersions);
        if (maxMajor != null) {
            return maxMajor;
        }
        return parseVersion(INITIAL_VERSION)[0];
    }

    private RuleVersion findDraftForMajor(List<RuleVersion> drafts, int major) {
        for (RuleVersion draft : drafts) {
            int[] parsed = parseVersionSafe(draft.getVersion());
            if (parsed != null && parsed[0] == major) {
                return draft;
            }
        }
        return null;
    }

    private RuleVersion findPublishedForMajor(List<RuleVersion> published, int major) {
        for (RuleVersion version : published) {
            int[] parsed = parseVersionSafe(version.getVersion());
            if (parsed != null && parsed[0] == major) {
                return version;
            }
        }
        return null;
    }

    private Integer findMaxPublishedMajor(List<RuleVersion> published) {
        Integer maxMajor = null;
        for (RuleVersion version : published) {
            int[] parsed = parseVersionSafe(version.getVersion());
            if (parsed == null) {
                continue;
            }
            if (maxMajor == null || parsed[0] > maxMajor) {
                maxMajor = parsed[0];
            }
        }
        return maxMajor;
    }

    private Integer findMaxPublishedMinorForMajor(List<RuleVersion> published, int major) {
        Integer maxMinor = null;
        for (RuleVersion version : published) {
            int[] parsed = parseVersionSafe(version.getVersion());
            if (parsed == null || parsed[0] != major) {
                continue;
            }
            if (maxMinor == null || parsed[1] > maxMinor) {
                maxMinor = parsed[1];
            }
        }
        return maxMinor;
    }

    private String resolveSavedBy(User user) {
        if (user == null || user.getUsername() == null) {
            throw new ValidationException("Authenticated user is required");
        }
        return user.getUsername();
    }

    private int clampLimit(Integer requestedLimit) {
        if (requestedLimit == null) {
            return 24;
        }
        return Math.min(Math.max(requestedLimit, 1), 100);
    }

    private String normalizeFilter(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isBlank() ? null : trimmed;
    }

    private String normalizeKindFilter(String value) {
        String normalized = normalizeFilter(value);
        if (normalized == null) {
            return null;
        }
        return normalized.toLowerCase().replace(' ', '-');
    }

    private String normalizeEnumFilter(String value) {
        String normalized = normalizeFilter(value);
        if (normalized == null) {
            return null;
        }
        return normalized.replace('-', '_').toUpperCase();
    }

    private RuleProvider parseCodingAgent(String codingAgent) {
        if (codingAgent == null || codingAgent.isBlank()) {
            return null;
        }
        try {
            return RuleProvider.from(codingAgent);
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Unsupported coding_agent: " + codingAgent);
        }
    }

    private RuleLifecycleStatus parseLifecycleStatus(String lifecycleStatus) {
        if (lifecycleStatus == null || lifecycleStatus.isBlank()) {
            return RuleLifecycleStatus.ACTIVE;
        }
        try {
            return RuleLifecycleStatus.valueOf(lifecycleStatus.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Unsupported lifecycle_status: " + lifecycleStatus);
        }
    }

    private boolean isActiveLifecycle(RuleLifecycleStatus lifecycleStatus) {
        return lifecycleStatus == null || lifecycleStatus == RuleLifecycleStatus.ACTIVE;
    }

    private String toApiCodingAgent(RuleProvider codingAgent) {
        if (codingAgent == null) {
            return null;
        }
        return codingAgent.name().toLowerCase().replace('_', '-');
    }

    private String parseScope(String scope) {
        String normalized = normalizeOptional(scope);
        if (normalized == null) {
            throw new ValidationException("scope is required");
        }
        String value = normalized.toLowerCase();
        if (!TEAM_SCOPE.equals(value) && !ORGANIZATION_SCOPE.equals(value)) {
            throw new ValidationException("Unsupported scope: " + scope);
        }
        return value;
    }

    private void validateIdForScope(String id, String scope, String fieldName) {
        if (TEAM_SCOPE.equals(scope) && !id.startsWith(TEAM_ID_PREFIX)) {
            throw new ValidationException(fieldName + " for team scope must start with '" + TEAM_ID_PREFIX + "'");
        }
        if (ORGANIZATION_SCOPE.equals(scope) && id.startsWith(TEAM_ID_PREFIX)) {
            throw new ValidationException(fieldName + " for organization scope must not start with '" + TEAM_ID_PREFIX + "'");
        }
    }

    private String resolveForkedBy(User user, String requestedForkedBy) {
        String normalized = normalizeOptional(requestedForkedBy);
        if (normalized != null) {
            return normalized;
        }
        return user == null ? null : normalizeOptional(user.getUsername());
    }

    private String normalizePlatformCode(String platformCode) {
        String normalized = normalizeOptional(platformCode);
        if (normalized == null) {
            throw new ValidationException("platform_code is required");
        }
        String value = normalized.toUpperCase();
        if (!ALLOWED_PLATFORM_CODES.contains(value)) {
            throw new ValidationException("Unsupported platform_code: " + platformCode);
        }
        return value;
    }

    private String parseRuleKind(String ruleKind) {
        String normalized = normalizeOptional(ruleKind);
        if (normalized == null) {
            return null;
        }
        String value = normalized.toLowerCase().replace(' ', '-');
        if (!ALLOWED_RULE_KINDS.contains(value)) {
            throw new ValidationException("Unsupported rule_kind: " + ruleKind);
        }
        return value;
    }

    private List<String> normalizeTags(List<String> tags) {
        if (tags == null || tags.isEmpty()) {
            return List.of();
        }
        List<String> normalized = new ArrayList<>();
        for (String tag : tags) {
            String value = normalizeOptional(tag);
            if (value != null && !normalized.contains(value)) {
                normalized.add(value);
            }
        }
        return normalized;
    }

    private String normalizeOptional(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isBlank() ? null : trimmed;
    }

    private void validateCodingAgentFrontmatter(RuleProvider codingAgent, ObjectNode frontmatter) {
        List<String> required = templateService.requiredFrontmatter(codingAgent);
        if (frontmatter == null) {
            if (required.isEmpty()) {
                return;
            }
            throw new ValidationException("Frontmatter is required for publish");
        }
        for (String field : required) {
            if (!frontmatter.hasNonNull(field)) {
                throw new ValidationException("Frontmatter field '" + field + "' is required for coding_agent " + codingAgent.name().toLowerCase());
            }
            JsonNode value = frontmatter.get(field);
            if (value.isTextual() && value.asText().isBlank()) {
                throw new ValidationException("Frontmatter field '" + field + "' must not be blank");
            }
            if (value.isArray() && value.size() == 0) {
                throw new ValidationException("Frontmatter field '" + field + "' must not be empty");
            }
        }
    }

    private int[] parseVersion(String version) {
        if (version == null || !version.matches("\\d+\\.\\d+(\\.\\d+)?")) {
            throw new ValidationException("Invalid version: " + version);
        }
        String[] parts = version.split("\\.");
        return new int[]{Integer.parseInt(parts[0]), Integer.parseInt(parts[1])};
    }

    private int[] parseVersionSafe(String version) {
        try {
            return parseVersion(version);
        } catch (ValidationException ex) {
            return null;
        }
    }

    private String nextMinor(String version) {
        int[] parts = parseVersion(version);
        return parts[0] + "." + (parts[1] + 1);
    }

}
