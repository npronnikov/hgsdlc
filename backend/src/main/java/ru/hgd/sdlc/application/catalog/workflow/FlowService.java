package ru.hgd.sdlc.application.catalog.workflow;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.catalog.skill.port.out.SkillRepository;
import ru.hgd.sdlc.application.catalog.subagent.port.out.SubagentRepository;
import ru.hgd.sdlc.application.publication.PublicationService;
import ru.hgd.sdlc.application.catalog.workflow.command.DeleteFlowDraftCommand;
import ru.hgd.sdlc.application.catalog.workflow.command.RequestFlowDeprecationCommand;
import ru.hgd.sdlc.application.catalog.workflow.command.SaveFlowCommand;
import ru.hgd.sdlc.application.catalog.workflow.port.in.FlowCommandUseCase;
import ru.hgd.sdlc.application.catalog.workflow.port.in.FlowQueryUseCase;
import ru.hgd.sdlc.application.catalog.workflow.port.out.WorkflowRepository;
import ru.hgd.sdlc.application.catalog.workflow.query.FlowCatalogQuery;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowCatalogPage;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowValidationResult;
import ru.hgd.sdlc.application.execution.support.HumanApprovalContract;
import ru.hgd.sdlc.domain.catalog.workflow.NodeKind;
import ru.hgd.sdlc.domain.auth.RoleAssignments;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.domain.auth.Role;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.validation.CatalogStorageRules;
import ru.hgd.sdlc.application.shared.validation.ViolationCollector;
import ru.hgd.sdlc.application.shared.validation.ViolationWire;
import ru.hgd.sdlc.domain.catalog.skill.SkillLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.skill.SkillStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.subagent.SubagentStatus;
import ru.hgd.sdlc.domain.publication.PublicationStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.shared.util.InstantUuidCursor;
import ru.hgd.sdlc.domain.catalog.workflow.FlowApprovalStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowLifecycleStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowStatus;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;

@Service
public class FlowService implements FlowQueryUseCase, FlowCommandUseCase {
    private static final String INITIAL_VERSION = "0.1";
    private static final Pattern FLOW_ID_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9-_]*$");
    private static final String TEAM_SCOPE = "team";
    private static final String ORGANIZATION_SCOPE = "organization";
    private static final String TEAM_ID_PREFIX = "team-";
    private static final List<String> ALLOWED_FLOW_KINDS = List.of("analysis", "code", "delivery", "full-cycle");
    private static final List<String> ALLOWED_PLATFORM_CODES = List.of("FRONT", "BACK", "DATA");

    private final WorkflowRepository repository;
    private final SkillRepository skillRepository;
    private final SubagentRepository subagentRepository;
    private final McpFlowReferenceValidator mcpFlowReferenceValidator;
    private final FlowYamlParser flowYamlParser;
    private final FlowValidator flowValidator;
    private final PublicationService publicationService;
    private final ClockPort clockPort;

    public FlowService(
            WorkflowRepository repository,
            SkillRepository skillRepository,
            SubagentRepository subagentRepository,
            McpFlowReferenceValidator mcpFlowReferenceValidator,
            FlowYamlParser flowYamlParser,
            FlowValidator flowValidator,
            PublicationService publicationService,
            ClockPort clockPort
    ) {
        this.repository = repository;
        this.skillRepository = skillRepository;
        this.subagentRepository = subagentRepository;
        this.mcpFlowReferenceValidator = mcpFlowReferenceValidator;
        this.flowYamlParser = flowYamlParser;
        this.flowValidator = flowValidator;
        this.publicationService = publicationService;
        this.clockPort = clockPort;
    }

    @Override
    public FlowValidationResult validate(String flowYaml) {
        try {
            FlowModel model = flowYamlParser.parse(flowYaml);
            List<String> errors = flowValidator.validate(model);
            ViolationCollector boundary = new ViolationCollector();
            FlowStorageBoundary.validate(model, boundary);
            if (!boundary.isEmpty() || !errors.isEmpty()) {
                List<ValidationViolation> structured = new java.util.ArrayList<>(boundary.violations());
                structured.addAll(ViolationWire.projectLegacy(errors));
                List<String> allErrors = new java.util.ArrayList<>(errors);
                boundary.messages().stream().filter(message -> !allErrors.contains(message)).forEach(allErrors::add);
                return new FlowValidationResult(false, allErrors, Map.of(), ViolationWire.wire(structured));
            }
            Map<String, FlowValidationResult.Assignments> assignments = new LinkedHashMap<>();
            for (NodeModel node : model.getNodes()) {
                if (NodeKind.HUMAN_APPROVAL.equals(flowValidator.normalizeNodeKind(node))) {
                    assignments.put(node.getId(), new FlowValidationResult.Assignments(
                            HumanApprovalContract.assignee(node).name(), HumanApprovalContract.reviewers(node), null));
                } else if (NodeKind.HUMAN_INPUT.equals(flowValidator.normalizeNodeKind(node))) {
                    assignments.put(node.getId(), new FlowValidationResult.Assignments(null, null,
                            node.getAllowedRoles() == null || node.getAllowedRoles().isEmpty()
                                    ? RoleAssignments.DEFAULT_INPUT_ROLES : node.getAllowedRoles()));
                }
            }
            return new FlowValidationResult(true, List.of(), assignments);
        } catch (ValidationException exception) {
            List<String> errors = exception.getErrors() == null
                    ? List.of(exception.getMessage()) : exception.getErrors();
            List<ValidationViolation> structured = exception.getViolations() == null
                    ? ViolationWire.projectLegacy(errors)
                    : exception.getViolations();
            return new FlowValidationResult(false, errors, Map.of(), ViolationWire.wire(structured));
        }
    }

    @Transactional(readOnly = true)
    @Override
    public List<FlowVersion> listLatest() {
        List<FlowVersion> all = repository.findAllByOrderBySavedAtDesc();
        Map<String, FlowVersion> latestPublished = new LinkedHashMap<>();
        Map<String, FlowVersion> latestDraft = new LinkedHashMap<>();
        for (FlowVersion version : all) {
            if (version.getStatus() == FlowStatus.PUBLISHED) {
                latestPublished.putIfAbsent(version.getFlowId(), version);
            } else {
                latestDraft.putIfAbsent(version.getFlowId(), version);
            }
        }
        Map<String, FlowVersion> latestByFlow = new LinkedHashMap<>();
        for (FlowVersion version : all) {
            if (latestByFlow.containsKey(version.getFlowId())) {
                continue;
            }
            FlowVersion published = latestPublished.get(version.getFlowId());
            latestByFlow.put(version.getFlowId(), published != null ? published : latestDraft.get(version.getFlowId()));
        }
        return new ArrayList<>(latestByFlow.values());
    }

    @Transactional(readOnly = true)
    @Override
    public FlowCatalogPage queryLatestForCatalog(FlowCatalogQuery query) {
        int effectiveLimit = clampLimit(query.limit());
        InstantUuidCursor.Parsed parsedCursor = InstantUuidCursor.decode(query.cursor(), "cursor");
        List<FlowVersion> rows = repository.queryLatestForCatalog(
                normalizeFilter(query.search()),
                normalizeAgentFilter(query.codingAgent()),
                normalizeFilter(query.teamCode()),
                normalizeFilter(query.scope()),
                normalizeFilter(query.platformCode()),
                normalizeKindFilter(query.flowKind()),
                normalizeFilter(query.riskLevel()),
                normalizeEnumFilter(query.lifecycleStatus()),
                normalizeFilter(query.tag()),
                normalizeEnumFilter(query.status()),
                normalizeFilter(query.version()),
                query.hasDescription(),
                parsedCursor == null ? null : parsedCursor.savedAt(),
                parsedCursor == null ? null : parsedCursor.id(),
                effectiveLimit + 1
        );
        boolean hasMore = rows.size() > effectiveLimit;
        List<FlowVersion> page = hasMore ? rows.subList(0, effectiveLimit) : rows;
        String nextCursor = null;
        if (hasMore && !page.isEmpty()) {
            FlowVersion last = page.get(page.size() - 1);
            nextCursor = InstantUuidCursor.encode(last.getSavedAt(), last.getId());
        }
        return new FlowCatalogPage(page, nextCursor, hasMore);
    }

    @Transactional(readOnly = true)
    @Override
    public FlowVersion getLatest(String flowId) {
        return repository.findFirstByFlowIdAndStatusOrderBySavedAtDesc(flowId, FlowStatus.PUBLISHED)
                .or(() -> repository.findFirstByFlowIdAndStatusOrderBySavedAtDesc(flowId, FlowStatus.DRAFT))
                .orElseThrow(() -> new NotFoundException("Flow not found: " + flowId));
    }

    @Transactional(readOnly = true)
    @Override
    public List<FlowVersion> getVersions(String flowId) {
        List<FlowVersion> versions = repository.findByFlowIdOrderBySavedAtDesc(flowId);
        if (versions.isEmpty()) {
            throw new NotFoundException("Flow not found: " + flowId);
        }
        return versions;
    }

    @Transactional(readOnly = true)
    @Override
    public FlowVersion getVersion(String flowId, String version) {
        return repository.findFirstByFlowIdAndVersionOrderBySavedAtDesc(flowId, version)
                .orElseThrow(() -> new NotFoundException("Flow version not found: " + flowId + "@" + version));
    }

    @Transactional
    @Override
    public void deleteDraft(DeleteFlowDraftCommand command) {
        String flowId = command.flowId();
        String version = command.version();
        User user = command.user();
        if (user == null || user.getUsername() == null || user.getUsername().isBlank()) {
            throw new ValidationException("Authenticated user is required");
        }
        FlowVersion entity = repository.findFirstByFlowIdAndVersionOrderBySavedAtDesc(flowId, version)
                .orElseThrow(() -> new NotFoundException("Flow version not found: " + flowId + "@" + version));
        if (entity.getStatus() != FlowStatus.DRAFT) {
            throw new ValidationException("Only draft flow version can be deleted");
        }
        ensureDraftIsEditable(entity);
        repository.delete(entity);
    }

    @Transactional
    @Override
    public FlowVersion requestDeprecation(RequestFlowDeprecationCommand command) {
        String flowId = command.flowId();
        User user = command.user();
        resolveSavedBy(user);
        FlowVersion published = repository.findFirstByFlowIdAndStatusOrderBySavedAtDesc(flowId, FlowStatus.PUBLISHED)
                .orElseThrow(() -> new NotFoundException("Published flow not found: " + flowId));
        if (!isActiveLifecycle(published.getLifecycleStatus())) {
            throw new ValidationException("Only active published flow can be deprecated");
        }
        int[] parsedVersion = parseVersionSafe(published.getVersion());
        if (parsedVersion == null) {
            throw new ValidationException("Invalid version: " + published.getVersion());
        }
        List<FlowVersion> allVersions = repository.findByFlowIdOrderBySavedAtDesc(flowId);
        List<FlowVersion> draftVersions = allVersions.stream()
                .filter((version) -> version.getStatus() == FlowStatus.DRAFT)
                .toList();
        FlowVersion existingDraft = findDraftForMajor(draftVersions, parsedVersion[0]);
        long resourceVersion = existingDraft == null ? 0L : existingDraft.getResourceVersion();
        SaveFlowCommand saveCommand = new SaveFlowCommand(
                published.getFlowId(),
                published.getFlowId(),
                published.getCodingAgent(),
                published.getTeamCode(),
                published.getPlatformCode(),
                published.getTags(),
                published.getFlowKind(),
                published.getRiskLevel(),
                published.getScope() == null ? ORGANIZATION_SCOPE : published.getScope(),
                "deprecated",
                published.getForkedFrom(),
                published.getForkedBy(),
                published.getSourceRef(),
                published.getSourcePath(),
                published.getFlowYaml(),
                true,
                false,
                published.getVersion(),
                resourceVersion,
                user
        );
        return doSave(saveCommand);
    }

    @Transactional
    @Override
    public FlowVersion save(SaveFlowCommand command) {
        return doSave(command);
    }

    // No TX contract of its own: runs in the caller's transaction (the public save wrapper
    // or requestDeprecation) — the internal call reads as a plain method, not a proxy bypass.
    private FlowVersion doSave(SaveFlowCommand command) {
        if (command == null) {
            throw new ValidationException("Request body is required");
        }
        if (command.flowYaml() == null || command.flowYaml().isBlank()) {
            throw new ValidationException("flow_yaml is required");
        }
        if (command.resourceVersion() == null) {
            throw new ValidationException("resource_version is required");
        }
        if (command.payloadFlowId() == null || command.payloadFlowId().isBlank()) {
            throw new ValidationException("flow_id is required");
        }
        if (command.platformCode() == null || command.platformCode().isBlank()) {
            throw new ValidationException("platform_code is required");
        }
        if (!FLOW_ID_PATTERN.matcher(command.payloadFlowId()).matches()) {
            throw new ValidationException("flow_id has invalid format");
        }
        if (!command.flowId().equals(command.payloadFlowId())) {
            throw new ValidationException("Path flowId does not match request flow_id");
        }
        String scope = parseScope(command.scope());

        FlowModel model = flowYamlParser.parse(command.flowYaml());
        if (model.getId() == null || model.getId().isBlank()) {
            throw new ValidationException("flow id is required in flow_yaml");
        }
        if (!command.flowId().equals(model.getId())) {
            throw new ValidationException("flow_yaml id does not match path flowId");
        }
        if (model.getTitle() == null || model.getTitle().isBlank()) {
            throw new ValidationException("title is required in flow_yaml");
        }
        if (model.getStartNodeId() == null || model.getStartNodeId().isBlank()) {
            throw new ValidationException("start_node_id is required in flow_yaml");
        }
        if (model.getFailureNodeId() == null || model.getFailureNodeId().isBlank()) {
            throw new ValidationException("failure_node_id is required in flow_yaml");
        }
        String codingAgent = normalizeCodingAgent(command.codingAgent());
        if (codingAgent == null) {
            throw new ValidationException("coding_agent is required");
        }
        model.setCodingAgent(codingAgent);

        boolean publish = Boolean.TRUE.equals(command.publish());
        boolean release = Boolean.TRUE.equals(command.release());
        boolean requestPublish = publish;
        boolean isPrivilegedTeamPublish = requestPublish && TEAM_SCOPE.equals(scope) && isPrivilegedUser(command.user());
        String flowKind = parseFlowKind(command.flowKind());
        FlowLifecycleStatus lifecycleStatus = parseLifecycleStatus(command.lifecycleStatus());

        List<String> validationErrors = flowValidator.validate(model);
        if (!validationErrors.isEmpty()) {
            throw new ValidationException(validationErrors.getFirst(), validationErrors);
        }
        if (publish) {
            List<String> publishErrors = flowValidator.validateForPublish(model);
            if (!publishErrors.isEmpty()) {
                throw new ValidationException(publishErrors.getFirst(), publishErrors);
            }
        }
        if (publish && lifecycleStatus == FlowLifecycleStatus.ACTIVE) {
            validateReferences(model, codingAgent);
        }

        List<FlowVersion> allVersions = repository.findByFlowIdOrderBySavedAtDesc(command.flowId());
        List<FlowVersion> publishedVersions = allVersions.stream()
                .filter((version) -> version.getStatus() == FlowStatus.PUBLISHED)
                .toList();
        List<FlowVersion> draftVersions = allVersions.stream()
                .filter((version) -> version.getStatus() == FlowStatus.DRAFT)
                .toList();
        int baseMajor = resolveBaseMajor(command.baseVersion(), publishedVersions);
        FlowVersion existingDraft = findDraftForMajor(draftVersions, baseMajor);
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
        String canonicalName = command.flowId() + "@" + version;
        String updatedYaml = command.flowYaml();

        FlowVersion entity;
        boolean useExistingDraft = existingDraft != null && (!publish || !release);
        if (useExistingDraft) {
            entity = existingDraft;
        } else {
            entity = new FlowVersion();
            entity.setId(UUID.randomUUID());
            entity.setResourceVersion(0L);
        }

        entity.setFlowId(command.flowId());
        entity.setVersion(version);
        entity.setCanonicalName(canonicalName);
        FlowStatus persistedStatus;
        FlowApprovalStatus approvalStatus;
        Instant now = clockPort.now();
        if (isPrivilegedTeamPublish) {
            persistedStatus = FlowStatus.DRAFT;
            approvalStatus = FlowApprovalStatus.DRAFT;
        } else if (requestPublish) {
            persistedStatus = FlowStatus.DRAFT;
            approvalStatus = FlowApprovalStatus.PENDING_APPROVAL;
        } else {
            persistedStatus = FlowStatus.DRAFT;
            approvalStatus = FlowApprovalStatus.DRAFT;
        }
        entity.setStatus(persistedStatus);
        entity.setApprovalStatus(approvalStatus);
        entity.setTitle(model.getTitle().trim());
        entity.setDescription(model.getDescription());
        entity.setStartNodeId(model.getStartNodeId().trim());
        entity.setCodingAgent(codingAgent);
        entity.setFlowYaml(updatedYaml);
        entity.setChecksum(null);
        entity.setTeamCode(normalizeOptional(command.teamCode()));
        entity.setPlatformCode(normalizePlatformCode(command.platformCode()));
        entity.setTags(normalizeTags(command.tags()));
        entity.setFlowKind(flowKind);
        entity.setRiskLevel(normalizeOptional(command.riskLevel()));
        entity.setScope(scope);
        if (TEAM_SCOPE.equals(scope)) {
            entity.setForkedFrom(normalizeOptional(command.forkedFrom()));
            entity.setForkedBy(resolveForkedBy(command.user(), command.forkedBy()));
        } else {
            entity.setForkedFrom(null);
            entity.setForkedBy(null);
        }
        entity.setApprovedBy(null);
        entity.setApprovedAt(null);
        entity.setPublishedAt(null);
        entity.setSourceRef(normalizeOptional(command.sourceRef()));
        entity.setSourcePath(normalizeOptional(command.sourcePath()));
        entity.setLifecycleStatus(lifecycleStatus);
        if (isPrivilegedTeamPublish) {
            entity.setPublicationStatus(PublicationStatus.DRAFT);
            entity.setLastPublishError(null);
            entity.setPublishedPrUrl(null);
            entity.setPublishedCommitSha(null);
        } else if (requestPublish) {
            entity.setPublicationStatus(PublicationStatus.PENDING_APPROVAL);
            entity.setLastPublishError(null);
            entity.setPublishedPrUrl(null);
            entity.setPublishedCommitSha(null);
        } else if (entity.getPublicationStatus() == null) {
            entity.setPublicationStatus(PublicationStatus.DRAFT);
        }
        entity.setSavedBy(resolveSavedBy(command.user()));
        entity.setSavedAt(now);

        // V01/V04/V14: проверяем фактически записываемые значения до repository.save —
        // понятный 400 вместо DB failure, без частичной записи и без обрезки входа.
        ViolationCollector storage = new ViolationCollector();
        CatalogStorageRules.text(storage, "/flow_id", "flow_id", entity.getFlowId(),
                CatalogStorageRules.IDENTIFIER_MAX);
        CatalogStorageRules.text(storage, "/flow_yaml/title", "title", entity.getTitle(),
                CatalogStorageRules.TITLE_MAX);
        CatalogStorageRules.text(storage, "/flow_yaml/description", "description", entity.getDescription(),
                CatalogStorageRules.FLOW_DESCRIPTION_MAX);
        CatalogStorageRules.text(storage, "/flow_yaml/start_node_id", "start_node_id", entity.getStartNodeId(),
                CatalogStorageRules.TITLE_MAX);
        CatalogStorageRules.text(storage, "/coding_agent", "coding_agent", codingAgent,
                CatalogStorageRules.CODING_AGENT_MAX);
        CatalogStorageRules.text(storage, "/risk_level", "risk_level", entity.getRiskLevel(),
                CatalogStorageRules.RISK_LEVEL_MAX);
        CatalogStorageRules.canonicalName(storage, "/flow_id", command.flowId(), version);
        CatalogStorageRules.sourceAndForkMetadata(storage, entity.getTeamCode(), entity.getSourceRef(),
                entity.getSourcePath(), entity.getForkedFrom(), entity.getForkedBy());
        CatalogStorageRules.tags(storage, entity.getTags());
        FlowStorageBoundary.validate(model, storage);
        storage.throwIfAny();

        FlowVersion saved = repository.save(entity);
        if (isPrivilegedTeamPublish) {
            return publicationService.directPublishFlow(saved, resolveSavedBy(command.user()));
        } else if (requestPublish) {
            publicationService.upsertFlowRequest(saved, resolveSavedBy(command.user()));
        }

        return saved;
    }

    private String normalizeCodingAgent(String codingAgent) {
        if (codingAgent == null || codingAgent.isBlank()) {
            return null;
        }
        return codingAgent.trim().toLowerCase().replace('-', '_');
    }

    private FlowLifecycleStatus parseLifecycleStatus(String lifecycleStatus) {
        if (lifecycleStatus == null || lifecycleStatus.isBlank()) {
            return FlowLifecycleStatus.ACTIVE;
        }
        try {
            return FlowLifecycleStatus.valueOf(lifecycleStatus.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Unsupported lifecycle_status: " + lifecycleStatus);
        }
    }

    private boolean isActiveLifecycle(FlowLifecycleStatus lifecycleStatus) {
        return lifecycleStatus == null || lifecycleStatus == FlowLifecycleStatus.ACTIVE;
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


    private boolean isPrivilegedUser(User user) {
        return user != null && user.hasAnyRole(Role.ADMIN, Role.FLOW_CONFIGURATOR);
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

    private String parseFlowKind(String flowKind) {
        String normalized = normalizeOptional(flowKind);
        if (normalized == null) {
            return null;
        }
        String value = normalized.toLowerCase().replace(' ', '-');
        if (!ALLOWED_FLOW_KINDS.contains(value)) {
            throw new ValidationException("Unsupported flow_kind: " + flowKind);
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

    private void validateReferences(FlowModel model, String codingAgent) {
        List<String> brokenSkills = new ArrayList<>();
        List<String> deprecatedSkills = new ArrayList<>();
        List<String> mismatchedSkills = new ArrayList<>();
        for (NodeModel node : model.getNodes()) {
            if (node.getSkillRefs() == null || node.getSkillRefs().isEmpty()) {
                continue;
            }
            for (String skillRef : node.getSkillRefs()) {
                if (skillRef == null || skillRef.isBlank()) {
                    continue;
                }
                var skill = skillRepository.findFirstByCanonicalNameAndStatus(skillRef, SkillStatus.PUBLISHED).orElse(null);
                if (skill == null) {
                    brokenSkills.add(skillRef);
                    continue;
                }
                if (skill.getLifecycleStatus() != null && skill.getLifecycleStatus() != SkillLifecycleStatus.ACTIVE) {
                    deprecatedSkills.add(skillRef);
                    continue;
                }
                if (!codingAgent.equals(skill.getCodingAgent().name().toLowerCase())) {
                    mismatchedSkills.add(skillRef);
                }
            }
        }
        List<String> brokenSubagents = new ArrayList<>();
        List<String> deprecatedSubagents = new ArrayList<>();
        List<String> mismatchedSubagents = new ArrayList<>();
        for (NodeModel node : model.getNodes()) {
            if (node.getSubagentRefs() == null || node.getSubagentRefs().isEmpty()) {
                continue;
            }
            for (String subagentRef : node.getSubagentRefs()) {
                if (subagentRef == null || subagentRef.isBlank()) {
                    continue;
                }
                var subagent = subagentRepository
                        .findFirstByCanonicalNameAndStatus(subagentRef, SubagentStatus.PUBLISHED)
                        .orElse(null);
                if (subagent == null) {
                    brokenSubagents.add(subagentRef);
                    continue;
                }
                if (subagent.getLifecycleStatus() != null
                        && subagent.getLifecycleStatus() != SubagentLifecycleStatus.ACTIVE) {
                    deprecatedSubagents.add(subagentRef);
                    continue;
                }
                if (subagent.getCodingAgent() != null
                        && !codingAgent.equals(subagent.getCodingAgent().name().toLowerCase())) {
                    mismatchedSubagents.add(subagentRef);
                }
            }
        }

        List<String> referenceErrors = new ArrayList<>();
        if (!brokenSkills.isEmpty()) {
            referenceErrors.add("Referenced skills not published: " + String.join(", ", brokenSkills));
        }
        if (!deprecatedSkills.isEmpty()) {
            referenceErrors.add("Referenced skills are deprecated: " + String.join(", ", deprecatedSkills));
        }
        if (!mismatchedSkills.isEmpty()) {
            referenceErrors.add("Referenced skills mismatch coding_agent: " + String.join(", ", mismatchedSkills));
        }
        if (!brokenSubagents.isEmpty()) {
            referenceErrors.add("Referenced subagents not published: " + String.join(", ", brokenSubagents));
        }
        if (!deprecatedSubagents.isEmpty()) {
            referenceErrors.add("Referenced subagents are deprecated: " + String.join(", ", deprecatedSubagents));
        }
        if (!mismatchedSubagents.isEmpty()) {
            referenceErrors.add("Referenced subagents mismatch coding_agent: " + String.join(", ", mismatchedSubagents));
        }
        referenceErrors.addAll(mcpFlowReferenceValidator.validate(model));
        if (!referenceErrors.isEmpty()) {
            throw new ValidationException(referenceErrors.getFirst(), referenceErrors);
        }
    }

    private String resolveDraftVersion(
            FlowVersion existingDraft,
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
            FlowVersion existingDraft,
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

    private void ensureDraftIsEditable(FlowVersion draft) {
        PublicationStatus publicationStatus = draft.getPublicationStatus();
        if (publicationStatus == PublicationStatus.PENDING_APPROVAL
                || publicationStatus == PublicationStatus.APPROVED
                || publicationStatus == PublicationStatus.PUBLISHING
                || publicationStatus == PublicationStatus.PUBLISHED) {
            throw new ValidationException("Flow draft is locked after publication request");
        }
    }

    private int resolveBaseMajor(String baseVersion, List<FlowVersion> publishedVersions) {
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

    private FlowVersion findDraftForMajor(List<FlowVersion> drafts, int major) {
        for (FlowVersion draft : drafts) {
            int[] parsed = parseVersionSafe(draft.getVersion());
            if (parsed != null && parsed[0] == major) {
                return draft;
            }
        }
        return null;
    }

    private Integer findMaxPublishedMajor(List<FlowVersion> published) {
        Integer maxMajor = null;
        for (FlowVersion version : published) {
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

    private Integer findMaxPublishedMinorForMajor(List<FlowVersion> published, int major) {
        Integer maxMinor = null;
        for (FlowVersion version : published) {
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

    private String normalizeAgentFilter(String value) {
        String normalized = normalizeFilter(value);
        if (normalized == null) {
            return null;
        }
        return normalized.replace('-', '_').toLowerCase();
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

}
