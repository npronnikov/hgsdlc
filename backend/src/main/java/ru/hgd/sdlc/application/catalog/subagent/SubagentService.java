package ru.hgd.sdlc.application.catalog.subagent;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.subagent.command.*;
import ru.hgd.sdlc.application.catalog.subagent.port.in.SubagentCommandUseCase;
import ru.hgd.sdlc.application.catalog.subagent.port.in.SubagentQueryUseCase;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.catalog.subagent.query.ListPendingPublicationQuery;
import ru.hgd.sdlc.application.catalog.subagent.query.SubagentCatalogQuery;
import ru.hgd.sdlc.application.catalog.subagent.result.SubagentCatalogPageResult;
import ru.hgd.sdlc.application.catalog.subagent.result.SubagentResult;
import ru.hgd.sdlc.application.catalog.subagent.result.SubagentSummaryResult;
import ru.hgd.sdlc.application.publication.PublicationService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.catalog.skill.TagEntity;
import ru.hgd.sdlc.domain.catalog.subagent.*;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.application.shared.validation.CatalogStorageRules;
import ru.hgd.sdlc.application.shared.validation.ViolationCollector;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.domain.shared.util.InstantUuidCursor;

import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

@Service
public class SubagentService implements SubagentQueryUseCase, SubagentCommandUseCase {
    private static final String INITIAL_VERSION = "0.1";
    private static final Pattern SUBAGENT_ID_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9-_]*$");
    private static final String TEAM_SCOPE = "team";
    private static final String ORGANIZATION_SCOPE = "organization";

    private final SubagentRepository repository;
    private final PublicationService publicationService;
    private final ClockPort clockPort;

    public SubagentService(
            SubagentRepository repository,
            PublicationService publicationService,
            ClockPort clockPort
    ) {
        this.repository = repository;
        this.publicationService = publicationService;
        this.clockPort = clockPort;
    }

    @Override
    @Transactional(readOnly = true)
    public List<SubagentSummaryResult> listLatest() {
        return listLatest(false, null);
    }

    /** См. SkillService.listLatest(boolean): includeDrafts нужен пикеру флоу-редактора. */
    @Override
    @Transactional(readOnly = true)
    public List<SubagentSummaryResult> listLatest(boolean includeDrafts, User user) {
        if (includeDrafts && (user == null || !user.hasAnyRole(Role.FLOW_CONFIGURATOR, Role.ADMIN))) {
            // См. SkillService.listLatest: черновики отдаём только оператору платформы.
            throw new ForbiddenException("include_drafts requires ADMIN or FLOW_CONFIGURATOR");
        }
        List<SubagentVersion> all = repository.findAllByOrderBySavedAtDesc();
        Map<String, SubagentVersion> latestPublished = new LinkedHashMap<>();
        Map<String, SubagentVersion> latestDraft = new LinkedHashMap<>();
        for (SubagentVersion version : all) {
            if (version.getStatus() == SubagentStatus.PUBLISHED) {
                latestPublished.putIfAbsent(version.getSubagentId(), version);
            } else {
                latestDraft.putIfAbsent(version.getSubagentId(), version);
            }
        }
        Map<String, SubagentVersion> latestBySubagent = new LinkedHashMap<>();
        for (SubagentVersion version : all) {
            if (latestBySubagent.containsKey(version.getSubagentId())) {
                continue;
            }
            SubagentVersion published = latestPublished.get(version.getSubagentId());
            latestBySubagent.put(version.getSubagentId(), published != null ? published : latestDraft.get(version.getSubagentId()));
        }
        List<SubagentVersion> result = new ArrayList<>(latestBySubagent.values());
        if (includeDrafts) {
            for (Map.Entry<String, SubagentVersion> entry : latestDraft.entrySet()) {
                SubagentVersion selected = latestBySubagent.get(entry.getKey());
                if (selected != null && !selected.getId().equals(entry.getValue().getId())) {
                    result.add(entry.getValue());
                }
            }
        }
        return result.stream().map(SubagentSummaryResult::new).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public SubagentCatalogPageResult queryLatestForCatalog(SubagentCatalogQuery query) {
        int effectiveLimit = clampLimit(query.limit());
        InstantUuidCursor.Parsed parsedCursor = InstantUuidCursor.decode(query.cursor(), "cursor");
        List<SubagentVersion> rows = repository.queryLatestForCatalog(
                normalizeFilter(query.search()),
                normalizeEnumFilter(query.codingAgent()),
                normalizeEnumFilter(query.status()),
                normalizeFilter(query.teamCode()),
                normalizeFilter(query.scope()),
                normalizeFilter(query.platformCode()),
                normalizeEnumFilter(query.lifecycleStatus()),
                normalizeFilter(query.version()),
                normalizeFilter(query.tag()),
                query.hasDescription(),
                parsedCursor == null ? null : parsedCursor.savedAt(),
                parsedCursor == null ? null : parsedCursor.id(),
                effectiveLimit + 1
        );
        boolean hasMore = rows.size() > effectiveLimit;
        List<SubagentVersion> page = hasMore ? rows.subList(0, effectiveLimit) : rows;
        String nextCursor = null;
        if (hasMore && !page.isEmpty()) {
            SubagentVersion last = page.get(page.size() - 1);
            nextCursor = InstantUuidCursor.encode(last.getSavedAt(), last.getId());
        }
        return new SubagentCatalogPageResult(page.stream().map(SubagentSummaryResult::new).toList(), nextCursor, hasMore);
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> listTags() {
        return repository.findAll().stream().map(TagEntity::getCode).sorted().toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<SubagentSummaryResult> listPendingPublication(ListPendingPublicationQuery query) {
        requireApprover(query.user());
        return repository.findByPublicationStatusOrderBySavedAtDesc(PublicationStatus.PENDING_APPROVAL).stream()
                .map(SubagentSummaryResult::new)
                .toList();
    }

    @Override
    // Read-only guard + delegation only (transaction audit, defect H1 — see the twin comment
    // in SkillService#approvePublication). The publication pipeline owns all writes;
    // approvedBy/approvedAt land in completeSubagentPublish.
    public SubagentResult approvePublication(ApproveSubagentPublicationCommand command) {
        requireApprover(command.user());
        SubagentVersion entity = repository.findFirstBySubagentIdAndVersionOrderBySavedAtDesc(command.subagentId(), command.version())
                .orElseThrow(() -> new NotFoundException("Subagent version not found: " + command.subagentId() + "@" + command.version()));
        if (entity.getPublicationStatus() != PublicationStatus.PENDING_APPROVAL) {
            throw new ValidationException("Subagent is not pending approval");
        }
        return new SubagentResult(publicationService.approveSubagentPublication(command.subagentId(), command.version(), command.user()));
    }

    @Override
    @Transactional
    public SubagentResult rejectPublication(RejectSubagentPublicationCommand command) {
        requireApprover(command.user());
        SubagentVersion entity = repository.findFirstBySubagentIdAndVersionOrderBySavedAtDesc(command.subagentId(), command.version())
                .orElseThrow(() -> new NotFoundException("Subagent version not found: " + command.subagentId() + "@" + command.version()));
        if (entity.getPublicationStatus() != PublicationStatus.PENDING_APPROVAL) {
            throw new ValidationException("Subagent is not pending approval");
        }
        entity.setApprovalStatus(SubagentApprovalStatus.REJECTED);
        entity.setStatus(SubagentStatus.DRAFT);
        entity.setSavedAt(clockPort.now());
        entity.setSavedBy(resolveSavedBy(command.user()));
        entity.setPublicationStatus(PublicationStatus.REJECTED);
        repository.save(entity);
        return new SubagentResult(publicationService.rejectSubagentPublication(
                command.subagentId(),
                command.version(),
                command.user(),
                "Rejected by approver"
        ));
    }

    @Override
    @Transactional
    public void deleteDraft(DeleteSubagentDraftCommand command) {
        resolveSavedBy(command.user());
        SubagentVersion entity = repository.findFirstBySubagentIdAndVersionOrderBySavedAtDesc(command.subagentId(), command.version())
                .orElseThrow(() -> new NotFoundException("Subagent version not found: " + command.subagentId() + "@" + command.version()));
        if (entity.getStatus() != SubagentStatus.DRAFT) {
            throw new ValidationException("Only draft subagent version can be deleted");
        }
        ensureDraftIsEditable(entity);
        repository.delete(entity);
    }

    @Override
    @Transactional
    public SubagentResult requestDeprecation(RequestSubagentDeprecationCommand command) {
        SubagentVersion published = repository.findFirstBySubagentIdAndStatusOrderBySavedAtDesc(command.subagentId(), SubagentStatus.PUBLISHED)
                .orElseThrow(() -> new NotFoundException("Published subagent not found: " + command.subagentId()));
        if (!isActiveLifecycle(published.getLifecycleStatus())) {
            throw new ValidationException("Only active published subagent can be deprecated");
        }
        int[] parsedVersion = parseVersionSafe(published.getVersion());
        if (parsedVersion == null) {
            throw new ValidationException("Invalid version: " + published.getVersion());
        }
        List<SubagentVersion> allVersions = repository.findBySubagentIdOrderBySavedAtDesc(command.subagentId());
        SubagentVersion existingDraft = findDraftForMajor(allVersions.stream()
                .filter((version) -> version.getStatus() == SubagentStatus.DRAFT)
                .toList(), parsedVersion[0]);
        long resourceVersion = existingDraft == null ? 0L : existingDraft.getResourceVersion();
        return doSave(new SaveSubagentCommand(
                command.subagentId(),
                published.getName(),
                published.getDescription(),
                published.getSubagentId(),
                toApiCodingAgent(published.getCodingAgent()),
                published.getTeamCode(),
                published.getPlatformCode(),
                published.getTags(),
                published.getScope() == null ? ORGANIZATION_SCOPE : published.getScope(),
                "deprecated",
                published.getForkedFrom(),
                published.getForkedBy(),
                published.getSourceRef(),
                published.getSourcePath(),
                published.getDefinitionContent(),
                true,
                false,
                published.getVersion(),
                resourceVersion,
                command.user()
        ));
    }

    @Override
    @Transactional(readOnly = true)
    public SubagentResult getLatest(String subagentId) {
        SubagentVersion version = repository.findFirstBySubagentIdAndStatusOrderBySavedAtDesc(subagentId, SubagentStatus.PUBLISHED)
                .or(() -> repository.findFirstBySubagentIdAndStatusOrderBySavedAtDesc(subagentId, SubagentStatus.DRAFT))
                .orElseThrow(() -> new NotFoundException("Subagent not found: " + subagentId));
        return new SubagentResult(version);
    }

    @Override
    @Transactional(readOnly = true)
    public List<SubagentSummaryResult> getVersions(String subagentId) {
        List<SubagentVersion> versions = repository.findBySubagentIdOrderBySavedAtDesc(subagentId);
        if (versions.isEmpty()) {
            throw new NotFoundException("Subagent not found: " + subagentId);
        }
        return versions.stream().map(SubagentSummaryResult::new).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public SubagentResult getVersion(String subagentId, String version) {
        SubagentVersion found = repository.findFirstBySubagentIdAndVersionOrderBySavedAtDesc(subagentId, version)
                .orElseThrow(() -> new NotFoundException("Subagent version not found: " + subagentId + "@" + version));
        return new SubagentResult(found);
    }

    @Override
    @Transactional
    public SubagentResult save(SaveSubagentCommand command) {
        return doSave(command);
    }

    // No TX contract of its own: runs in the caller's transaction (the public save wrapper
    // or requestDeprecation) — the internal call reads as a plain method, not a proxy bypass.
    private SubagentResult doSave(SaveSubagentCommand command) {
        if (command == null) {
            throw new ValidationException("Request body is required");
        }
        if (command.resourceVersion() == null) {
            throw new ValidationException("resource_version is required");
        }
        if (command.name() == null || command.name().isBlank()) {
            throw new ValidationException("name is required");
        }
        if (command.description() == null || command.description().isBlank()) {
            throw new ValidationException("description is required");
        }
        if (command.teamCode() == null || command.teamCode().isBlank()) {
            throw new ValidationException("team_code is required");
        }
        if (command.platformCode() == null || command.platformCode().isBlank()) {
            throw new ValidationException("platform_code is required");
        }
        if (command.payloadSubagentId() == null || command.payloadSubagentId().isBlank()) {
            throw new ValidationException("subagent_id is required");
        }
        if (!SUBAGENT_ID_PATTERN.matcher(command.payloadSubagentId()).matches()) {
            throw new ValidationException("subagent_id has invalid format");
        }
        if (!command.subagentId().equals(command.payloadSubagentId())) {
            throw new ValidationException("Path subagentId does not match request subagent_id");
        }
        if (command.definitionContent() == null || command.definitionContent().isBlank()) {
            throw new ValidationException("definition_content is required");
        }
        String scope = parseScope(command.scope());
        SubagentProvider codingAgent = parseCodingAgent(command.codingAgent());
        if (codingAgent == null) {
            throw new ValidationException("coding_agent is required");
        }
        boolean publish = Boolean.TRUE.equals(command.publish());
        boolean release = Boolean.TRUE.equals(command.release());
        boolean isPrivilegedTeamPublish = publish && TEAM_SCOPE.equals(scope) && isPrivilegedUser(command.user());
        SubagentLifecycleStatus lifecycleStatus = parseLifecycleStatus(command.lifecycleStatus());
        List<String> normalizedTags = normalizeTags(command.tags());
        String definitionContent = normalizeText(command.definitionContent());

        List<SubagentVersion> allVersions = repository.findBySubagentIdOrderBySavedAtDesc(command.subagentId());
        List<SubagentVersion> publishedVersions = allVersions.stream()
                .filter((version) -> version.getStatus() == SubagentStatus.PUBLISHED)
                .toList();
        List<SubagentVersion> draftVersions = allVersions.stream()
                .filter((version) -> version.getStatus() == SubagentStatus.DRAFT)
                .toList();
        int baseMajor = resolveBaseMajor(command.baseVersion(), publishedVersions);
        SubagentVersion existingDraft = findDraftForMajor(draftVersions, baseMajor);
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
        String canonicalName = command.subagentId() + "@" + version;
        SubagentVersion entity;
        boolean useExistingDraft = existingDraft != null && (!publish || !release);
        if (useExistingDraft) {
            entity = existingDraft;
        } else {
            entity = new SubagentVersion();
            entity.setId(UUID.randomUUID());
            entity.setResourceVersion(0L);
        }

        Instant now = clockPort.now();
        entity.setSubagentId(command.subagentId());
        entity.setVersion(version);
        entity.setCanonicalName(canonicalName);
        entity.setStatus(SubagentStatus.DRAFT);
        entity.setApprovalStatus(publish && !isPrivilegedTeamPublish
                ? SubagentApprovalStatus.PENDING_APPROVAL
                : SubagentApprovalStatus.DRAFT);
        entity.setName(command.name().trim());
        entity.setDescription(command.description().trim());
        entity.setCodingAgent(codingAgent);
        entity.setTeamCode(command.teamCode().trim());
        entity.setPlatformCode(normalizePlatformCode(command.platformCode()));
        entity.setTags(normalizedTags);
        entity.setScope(scope);
        entity.setLifecycleStatus(lifecycleStatus);
        if (TEAM_SCOPE.equals(scope)) {
            entity.setForkedFrom(normalizeOptional(command.forkedFrom()));
            entity.setForkedBy(resolveForkedBy(command.user(), command.forkedBy()));
        } else {
            entity.setForkedFrom(null);
            entity.setForkedBy(null);
        }
        entity.setSourceRef(normalizeOptional(command.sourceRef()));
        entity.setSourcePath(normalizeOptional(command.sourcePath()));
        entity.setDefinitionContent(definitionContent);
        entity.setChecksum(ChecksumUtil.sha256(definitionContent));
        entity.setSavedBy(resolveSavedBy(command.user()));
        entity.setSavedAt(now);
        if (isPrivilegedTeamPublish) {
            entity.setPublicationStatus(PublicationStatus.DRAFT);
            entity.setLastPublishError(null);
            entity.setPublishedPrUrl(null);
            entity.setPublishedCommitSha(null);
        } else if (publish) {
            entity.setPublicationStatus(PublicationStatus.PENDING_APPROVAL);
            entity.setLastPublishError(null);
            entity.setPublishedPrUrl(null);
            entity.setPublishedCommitSha(null);
        } else if (entity.getPublicationStatus() == null) {
            entity.setPublicationStatus(PublicationStatus.DRAFT);
        }
        entity.setApprovedBy(null);
        entity.setApprovedAt(null);
        entity.setPublishedAt(null);

        // V03/V04: описание 512, name/subagent_id 255, tags 128 — до записи.
        ViolationCollector storage = new ViolationCollector();
        CatalogStorageRules.text(storage, "/name", "name", entity.getName(), CatalogStorageRules.IDENTIFIER_MAX);
        CatalogStorageRules.text(storage, "/subagent_id", "subagent_id", entity.getSubagentId(),
                CatalogStorageRules.IDENTIFIER_MAX);
        CatalogStorageRules.text(storage, "/description", "description", entity.getDescription(),
                CatalogStorageRules.SUBAGENT_DESCRIPTION_MAX);
        CatalogStorageRules.canonicalName(storage, "/subagent_id", command.subagentId(), version);
        CatalogStorageRules.sourceAndForkMetadata(storage, entity.getTeamCode(), entity.getSourceRef(),
                entity.getSourcePath(), entity.getForkedFrom(), entity.getForkedBy());
        CatalogStorageRules.tags(storage, normalizedTags);
        storage.throwIfAny();

        SubagentVersion saved = repository.save(entity);
        ensureTagsExist(normalizedTags);
        String actor = resolveSavedBy(command.user());
        if (isPrivilegedTeamPublish) {
            return new SubagentResult(publicationService.directPublishSubagent(saved, actor));
        } else if (publish) {
            publicationService.upsertSubagentRequest(saved, actor);
        }
        return new SubagentResult(saved);
    }

    private boolean isPrivilegedUser(User user) {
        return user != null && user.hasAnyRole(Role.ADMIN, Role.FLOW_CONFIGURATOR);
    }

    private void ensureDraftIsEditable(SubagentVersion draft) {
        PublicationStatus publicationStatus = draft.getPublicationStatus();
        if (publicationStatus == PublicationStatus.PENDING_APPROVAL
                || publicationStatus == PublicationStatus.APPROVED
                || publicationStatus == PublicationStatus.PUBLISHING
                || publicationStatus == PublicationStatus.PUBLISHED) {
            throw new ValidationException("Subagent draft is locked after publication request");
        }
    }

    private String resolveDraftVersion(SubagentVersion existingDraft, Integer maxMinorForMajor, int baseMajor, boolean publishedEmpty) {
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
            SubagentVersion existingDraft,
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

    private int resolveBaseMajor(String baseVersion, List<SubagentVersion> publishedVersions) {
        if (baseVersion != null && !baseVersion.isBlank()) {
            int[] parsed = parseVersionSafe(baseVersion);
            if (parsed != null) {
                return parsed[0];
            }
        }
        Integer maxMajor = findMaxPublishedMajor(publishedVersions);
        return maxMajor == null ? parseVersion(INITIAL_VERSION)[0] : maxMajor;
    }

    private SubagentVersion findDraftForMajor(List<SubagentVersion> drafts, int major) {
        for (SubagentVersion draft : drafts) {
            int[] parsed = parseVersionSafe(draft.getVersion());
            if (parsed != null && parsed[0] == major) {
                return draft;
            }
        }
        return null;
    }

    private Integer findMaxPublishedMajor(List<SubagentVersion> published) {
        Integer maxMajor = null;
        for (SubagentVersion version : published) {
            int[] parsed = parseVersionSafe(version.getVersion());
            if (parsed != null && (maxMajor == null || parsed[0] > maxMajor)) {
                maxMajor = parsed[0];
            }
        }
        return maxMajor;
    }

    private Integer findMaxPublishedMinorForMajor(List<SubagentVersion> published, int major) {
        Integer maxMinor = null;
        for (SubagentVersion version : published) {
            int[] parsed = parseVersionSafe(version.getVersion());
            if (parsed != null && parsed[0] == major && (maxMinor == null || parsed[1] > maxMinor)) {
                maxMinor = parsed[1];
            }
        }
        return maxMinor;
    }

    private int[] parseVersion(String version) {
        int[] parsed = parseVersionSafe(version);
        if (parsed == null) {
            throw new ValidationException("Invalid version: " + version);
        }
        return parsed;
    }

    private int[] parseVersionSafe(String version) {
        if (version == null || version.isBlank()) {
            return null;
        }
        String[] parts = version.split("\\.");
        if (parts.length != 2) {
            return null;
        }
        try {
            return new int[] {Integer.parseInt(parts[0]), Integer.parseInt(parts[1])};
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private String resolveSavedBy(User user) {
        if (user == null || user.getUsername() == null) {
            throw new ValidationException("Authenticated user is required");
        }
        return user.getUsername();
    }

    // См. SkillService.requireApprover: отказ по роли — 403, а не 400.
    private void requireApprover(User user) {
        if (user == null || !user.hasAnyRole(Role.FLOW_CONFIGURATOR, Role.ADMIN)) {
            throw new ForbiddenException("Approver role is required");
        }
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

    private String normalizeEnumFilter(String value) {
        String normalized = normalizeFilter(value);
        if (normalized == null) {
            return null;
        }
        return normalized.replace('-', '_').toUpperCase();
    }

    private SubagentProvider parseCodingAgent(String codingAgent) {
        if (codingAgent == null || codingAgent.isBlank()) {
            return null;
        }
        try {
            return SubagentProvider.from(codingAgent);
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Unsupported coding_agent: " + codingAgent);
        }
    }

    private SubagentLifecycleStatus parseLifecycleStatus(String lifecycleStatus) {
        try {
            return SubagentLifecycleStatus.from(lifecycleStatus == null ? "active" : lifecycleStatus);
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Unsupported lifecycle_status: " + lifecycleStatus);
        }
    }

    private boolean isActiveLifecycle(SubagentLifecycleStatus lifecycleStatus) {
        return lifecycleStatus == null || lifecycleStatus == SubagentLifecycleStatus.ACTIVE;
    }

    private String toApiCodingAgent(SubagentProvider codingAgent) {
        return codingAgent == null ? null : codingAgent.name().toLowerCase().replace('_', '-');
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

    private String resolveForkedBy(User user, String requestedForkedBy) {
        String normalized = normalizeOptional(requestedForkedBy);
        return normalized != null ? normalized : (user == null ? null : normalizeOptional(user.getUsername()));
    }

    private String normalizePlatformCode(String platformCode) {
        String normalized = platformCode.trim().toUpperCase();
        if (!List.of("FRONT", "BACK", "DATA").contains(normalized)) {
            throw new ValidationException("Unsupported platform_code: " + platformCode);
        }
        return normalized;
    }

    private List<String> normalizeTags(List<String> tags) {
        if (tags == null || tags.isEmpty()) {
            return List.of();
        }
        List<String> normalized = new ArrayList<>();
        for (String tag : tags) {
            String value = normalizeOptional(tag);
            if (value == null) {
                continue;
            }
            String code = value.toLowerCase().replace(' ', '-');
            if (!normalized.contains(code)) {
                normalized.add(code);
            }
        }
        return normalized;
    }

    private void ensureTagsExist(List<String> tags) {
        if (tags == null || tags.isEmpty()) {
            return;
        }
        List<TagEntity> existing = repository.findByCodeIn(tags);
        List<String> existingCodes = existing.stream().map(TagEntity::getCode).toList();
        Instant now = clockPort.now();
        List<TagEntity> toCreate = tags.stream()
                .filter((code) -> !existingCodes.contains(code))
                .map((code) -> TagEntity.builder()
                        .code(code)
                        .name(code)
                        .createdAt(now)
                        .updatedAt(now)
                        .build())
                .toList();
        if (!toCreate.isEmpty()) {
            repository.saveAllTags(toCreate);
        }
    }

    private String normalizeText(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\r\n", "\n").replace('\r', '\n');
    }

    private String normalizeOptional(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isBlank() ? null : trimmed;
    }
}
