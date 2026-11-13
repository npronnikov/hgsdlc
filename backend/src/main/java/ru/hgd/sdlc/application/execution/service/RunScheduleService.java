package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.scheduling.support.CronExpression;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.command.CreateRunScheduleCommand;
import ru.hgd.sdlc.application.execution.command.RunOutboundHookEntry;
import ru.hgd.sdlc.application.execution.exception.RunParallelismConflictException;
import ru.hgd.sdlc.application.execution.port.in.ExecutionStartUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.support.CreateRunValidator;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.ScmProviderUsageService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateScheduleBindingService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunScheduleEntity;
import ru.hgd.sdlc.domain.execution.RunScheduleOverlapStrategy;
import ru.hgd.sdlc.domain.execution.RunScheduleStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Service
public class RunScheduleService {
    private static final Logger log = LoggerFactory.getLogger(RunScheduleService.class);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<List<Map<String, String>>> OUTBOUND_HOOKS_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<List<String>> STRING_LIST_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<Map<String, String>> STRING_MAP_TYPE = new TypeReference<>() {
    };

    private final ExecutionRunScheduleRepository scheduleRepository;
    private final ExecutionRunRepository runRepository;
    private final ExecutionStartUseCase executionStartUseCase;
    private final CreateRunValidator createRunValidator;
    private final JsonPayloads jsonPayloads;
    private final ObjectMapper objectMapper;
    private final ClockPort clockPort;
    private final IdentityPort identityPort;
    private final ProjectRepository projectRepository;
    private final ScmProviderUsageService scmProviderUsageService;
    private final ExternalGateScheduleBindingService externalGateBindings;
    private final org.springframework.transaction.support.TransactionTemplate finalization;

    public RunScheduleService(
            ExecutionRunScheduleRepository scheduleRepository,
            ExecutionRunRepository runRepository,
            ExecutionStartUseCase executionStartUseCase,
            CreateRunValidator createRunValidator,
            JsonPayloads jsonPayloads,
            ObjectMapper objectMapper,
            ClockPort clockPort,
            IdentityPort identityPort,
            ProjectRepository projectRepository,
            ScmProviderUsageService scmProviderUsageService,
            ExternalGateScheduleBindingService externalGateBindings,
            org.springframework.transaction.PlatformTransactionManager transactionManager
    ) {
        this.scheduleRepository = scheduleRepository;
        this.runRepository = runRepository;
        this.executionStartUseCase = executionStartUseCase;
        this.createRunValidator = createRunValidator;
        this.jsonPayloads = jsonPayloads;
        this.objectMapper = objectMapper;
        this.clockPort = clockPort;
        this.identityPort = identityPort;
        this.projectRepository = projectRepository;
        this.scmProviderUsageService = scmProviderUsageService;
        this.externalGateBindings = externalGateBindings;
        this.finalization = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
    }

    @Transactional
    public RunScheduleEntity create(CreateRunScheduleCommand command, User user) {
        validateCreateCommand(command);
        String cronExpr = normalizeCron(command.cronExpr());
        ZoneId zoneId = parseZone(command.timezone());
        CronExpression cron = parseCron(cronExpr);
        Instant now = clockPort.now();
        Instant nextFireAt = requireNextFire(cron, zoneId, now);
        String targetBranch = createRunValidator.normalizeBranch(command.targetBranch());
        String workBranch = normalizeWorkBranch(command.workBranch(), targetBranch);
        RunPublishMode publishMode = createRunValidator.resolvePublishMode(command.publishMode());
        scmProviderUsageService.validateProjectPublishMode(resolveProject(command.projectId()), publishMode);
        RunGateMode gateMode = createRunValidator.resolveGateMode(command.gateMode());
        AiSessionMode aiSessionMode = createRunValidator.resolveAiSessionMode(command.aiSessionMode());
        RunScheduleOverlapStrategy overlapStrategy = resolveOverlapStrategy(command.overlapStrategy());
        String actorId = identityPort.resolveActorId(user);
        Map<String, String> bindings = externalGateBindings.resolve(
                command.projectId(), command.flowCanonicalName(),
                command.externalGateBindings() == null ? Map.of() : command.externalGateBindings());

        RunScheduleEntity entity = RunScheduleEntity.builder()
                .id(UUID.randomUUID())
                .projectId(command.projectId())
                .flowCanonicalName(command.flowCanonicalName().trim())
                .targetBranch(targetBranch)
                .featureRequest(command.featureRequest().trim())
                .aiSessionMode(aiSessionMode)
                .publishMode(publishMode)
                .gateMode(gateMode)
                .workBranch(workBranch)
                .envJson(jsonPayloads.toJson(command.env() == null ? Map.of() : command.env()))
                .outboundHooksJson(toOutboundHooksJson(command.outboundHooks()))
                .repositoryAliasesJson(jsonPayloads.toJson(command.repositoryAliases()))
                .repositoryAliasMappingJson(jsonPayloads.toJson(command.repositoryAliasMapping()))
                .flowRepositoryAlias(command.flowRepositoryAlias())
                .repositoryBranchOverridesJson(jsonPayloads.toJson(command.repositoryBranchOverrides()))
                .externalGateBindingsJson(jsonPayloads.toJson(bindings))
                .debugMode(Boolean.TRUE.equals(command.debugMode()))
                .cronExpr(cronExpr)
                .timezone(zoneId.getId())
                .overlapStrategy(overlapStrategy)
                .status(RunScheduleStatus.ACTIVE)
                .queueOnePending(false)
                .nextFireAt(nextFireAt)
                .lastFireAt(null)
                .lastRunId(null)
                .lastRunStatus(null)
                .createdBy(actorId)
                .createdAt(now)
                .updatedAt(now)
                .build();
        return scheduleRepository.save(entity);
    }

    @Transactional(readOnly = true)
    public List<RunScheduleEntity> list(UUID projectId) {
        if (projectId == null) {
            return scheduleRepository.findAllByOrderByCreatedAtDesc();
        }
        return scheduleRepository.findByProjectIdOrderByCreatedAtDesc(projectId);
    }

    @Transactional
    public RunScheduleEntity update(UUID scheduleId, CreateRunScheduleCommand command) {
        validateCreateCommand(command);
        RunScheduleEntity schedule = getSchedule(scheduleId);
        String cronExpr = normalizeCron(command.cronExpr());
        ZoneId zoneId = parseZone(command.timezone());
        RunPublishMode publishMode = createRunValidator.resolvePublishMode(command.publishMode());
        RunGateMode gateMode = createRunValidator.resolveGateMode(command.gateMode());
        Instant now = clockPort.now();
        Instant nextFireAt = requireNextFire(parseCron(cronExpr), zoneId, now);
        scmProviderUsageService.validateProjectPublishMode(resolveProject(command.projectId()), publishMode);
        Map<String, String> requestedBindings = command.externalGateBindings() == null
                ? parseStringMapJson(schedule.getExternalGateBindingsJson()) : command.externalGateBindings();
        Map<String, String> bindings = externalGateBindings.resolve(
                command.projectId(), command.flowCanonicalName(), requestedBindings);

        schedule.setProjectId(command.projectId());
        schedule.setTargetBranch(createRunValidator.normalizeBranch(command.targetBranch()));
        schedule.setFlowCanonicalName(command.flowCanonicalName().trim());
        schedule.setFeatureRequest(command.featureRequest().trim());
        schedule.setAiSessionMode(createRunValidator.resolveAiSessionMode(command.aiSessionMode()));
        schedule.setPublishMode(publishMode);
        schedule.setGateMode(gateMode);
        schedule.setWorkBranch(normalizeWorkBranch(command.workBranch(), schedule.getTargetBranch()));
        schedule.setEnvJson(jsonPayloads.toJson(command.env() == null ? Map.of() : command.env()));
        schedule.setOutboundHooksJson(toOutboundHooksJson(command.outboundHooks()));
        schedule.setRepositoryAliasesJson(jsonPayloads.toJson(command.repositoryAliases()));
        schedule.setRepositoryAliasMappingJson(jsonPayloads.toJson(command.repositoryAliasMapping()));
        schedule.setFlowRepositoryAlias(command.flowRepositoryAlias());
        schedule.setRepositoryBranchOverridesJson(jsonPayloads.toJson(command.repositoryBranchOverrides()));
        schedule.setExternalGateBindingsJson(jsonPayloads.toJson(bindings));
        schedule.setLastLaunchErrorCode(null);
        schedule.setLastLaunchErrorMessage(null);
        schedule.setDebugMode(Boolean.TRUE.equals(command.debugMode()));
        schedule.setCronExpr(cronExpr);
        schedule.setTimezone(zoneId.getId());
        schedule.setOverlapStrategy(resolveOverlapStrategy(command.overlapStrategy()));
        schedule.setQueueOnePending(false);
        schedule.setNextFireAt(nextFireAt);
        schedule.setUpdatedAt(now);
        return scheduleRepository.save(schedule);
    }

    @Transactional
    public RunScheduleEntity pause(UUID scheduleId) {
        RunScheduleEntity schedule = getSchedule(scheduleId);
        if (schedule.getStatus() == RunScheduleStatus.PAUSED) {
            return schedule;
        }
        schedule.setStatus(RunScheduleStatus.PAUSED);
        schedule.setUpdatedAt(clockPort.now());
        return scheduleRepository.save(schedule);
    }

    @Transactional
    public RunScheduleEntity resume(UUID scheduleId) {
        RunScheduleEntity schedule = getSchedule(scheduleId);
        Instant now = clockPort.now();
        createRunValidator.validateCreateRunCommand(toCreateRunCommand(schedule, now));
        validateFieldLengths(schedule.getCronExpr(), schedule.getTimezone(), schedule.getFlowCanonicalName(),
                schedule.getTargetBranch(), schedule.getWorkBranch(), schedule.getFlowRepositoryAlias());
        Instant nextFireAt = requireNextFire(parseCron(schedule.getCronExpr()), parseZone(schedule.getTimezone()), now);
        externalGateBindings.validateStored(schedule.getProjectId(), schedule.getFlowCanonicalName(),
                parseStringMapJson(schedule.getExternalGateBindingsJson()));
        if (schedule.getStatus() == RunScheduleStatus.ACTIVE) {
            return schedule;
        }
        schedule.setStatus(RunScheduleStatus.ACTIVE);
        schedule.setNextFireAt(nextFireAt);
        schedule.setUpdatedAt(now);
        return scheduleRepository.save(schedule);
    }

    @Transactional
    public void delete(UUID scheduleId) {
        if (!scheduleRepository.existsById(scheduleId)) {
            throw new NotFoundException("Run schedule not found: " + scheduleId);
        }
        scheduleRepository.deleteById(scheduleId);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public RunScheduleEntity triggerNow(UUID scheduleId) {
        return dispatchPrepared(scheduleId, clockPort.now(), true);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.NOT_SUPPORTED)
    public RunScheduleEntity dispatchDueSchedule(UUID scheduleId, Instant now) {
        return dispatchPrepared(scheduleId, now, false);
    }

    private RunScheduleEntity dispatchPrepared(UUID scheduleId, Instant now, boolean trigger) {
        RunScheduleEntity snapshot = getSchedule(scheduleId);
        if (snapshot.getStatus() != RunScheduleStatus.ACTIVE) {
            if (trigger) { throw new ValidationException("Schedule is paused"); }
            return snapshot;
        }
        if (!trigger && snapshot.getNextFireAt() != null && snapshot.getNextFireAt().isAfter(now)) {
            return snapshot;
        }
        Instant window = trigger || snapshot.getNextFireAt() == null ? now : snapshot.getNextFireAt();
        PreparedRunCreation prepared = null;
        RuntimeException preparationFailure = null;
        try {
            externalGateBindings.validateStored(snapshot.getProjectId(), snapshot.getFlowCanonicalName(),
                    parseStringMapJson(snapshot.getExternalGateBindingsJson()));
            prepared = executionStartUseCase.prepareRun(toCreateRunCommand(snapshot,
                    snapshot.isQueueOnePending() ? now : window), null);
        } catch (RuntimeException ex) {
            preparationFailure = ex;
        }
        final PreparedRunCreation creation = prepared;
        final RuntimeException failure = preparationFailure;
        try {
            return finalization.execute(status -> {
                // Match the common creation lock order before acquiring the schedule row.
                projectRepository.lockById(snapshot.getProjectId());
                RunScheduleEntity schedule = scheduleRepository.findByIdForUpdate(scheduleId).orElse(null);
                if (schedule == null) { return null; }
                if (schedule.getResourceVersion() != snapshot.getResourceVersion()
                        || schedule.getStatus() != RunScheduleStatus.ACTIVE) { return schedule; }
                if (trigger) {
                    try { launchAndMark(schedule, now, creation, failure); }
                    catch (RunParallelismConflictException ex) { markParallelismBlocked(schedule, ex); }
                    schedule.setUpdatedAt(now);
                    return scheduleRepository.save(schedule);
                }
                return switch (schedule.getOverlapStrategy()) {
                    case SKIP -> dispatchSkip(schedule, now, window, creation, failure);
                    case QUEUE_ONE -> dispatchQueueOne(schedule, now, window, creation, failure);
                    case START_ANYWAY -> dispatchStartAnyway(schedule, now, window, creation, failure);
                };
            });
        } finally {
            if (prepared != null) { prepared.close(); }
        }
    }

    private RunScheduleEntity dispatchSkip(RunScheduleEntity schedule, Instant now, Instant window,
            PreparedRunCreation creation, RuntimeException failure) {
        if (hasActiveRun(schedule.getId())) {
            schedule.setLastFireAt(window);
            schedule.setNextFireAt(computeNextFire(schedule.getCronExpr(), schedule.getTimezone(), now));
            schedule.setUpdatedAt(now);
            return scheduleRepository.save(schedule);
        }
        try {
            launchAndMark(schedule, now, creation, failure);
        } catch (RunParallelismConflictException ex) {
            // A run from another schedule or a manual launch occupies the branch.
            // SKIP consumes this window without turning an overlap into a failure.
        }
        schedule.setLastFireAt(window);
        schedule.setNextFireAt(computeNextFire(schedule.getCronExpr(), schedule.getTimezone(), now));
        schedule.setQueueOnePending(false);
        schedule.setUpdatedAt(now);
        return scheduleRepository.save(schedule);
    }

    private RunScheduleEntity dispatchQueueOne(RunScheduleEntity schedule, Instant now, Instant window,
            PreparedRunCreation creation, RuntimeException failure) {
        if (hasActiveRun(schedule.getId())) {
            if (!schedule.isQueueOnePending()) {
                schedule.setQueueOnePending(true);
            }
            schedule.setLastFireAt(window);
            schedule.setUpdatedAt(now);
            return scheduleRepository.save(schedule);
        }
        try {
            launchAndMark(schedule, now, creation, failure);
        } catch (RunParallelismConflictException ex) {
            schedule.setQueueOnePending(true);
            schedule.setLastFireAt(window);
            schedule.setUpdatedAt(now);
            return scheduleRepository.save(schedule);
        }
        schedule.setQueueOnePending(false);
        schedule.setLastFireAt(window);
        schedule.setNextFireAt(computeNextFire(schedule.getCronExpr(), schedule.getTimezone(), now));
        schedule.setUpdatedAt(now);
        return scheduleRepository.save(schedule);
    }

    private RunScheduleEntity dispatchStartAnyway(RunScheduleEntity schedule, Instant now, Instant window,
            PreparedRunCreation creation, RuntimeException failure) {
        try {
            launchAndMark(schedule, now, creation, failure);
        } catch (RunParallelismConflictException ex) {
            markParallelismBlocked(schedule, ex);
        }
        schedule.setQueueOnePending(false);
        schedule.setLastFireAt(window);
        schedule.setNextFireAt(computeNextFire(schedule.getCronExpr(), schedule.getTimezone(), now));
        schedule.setUpdatedAt(now);
        return scheduleRepository.save(schedule);
    }

    private void launchAndMark(RunScheduleEntity schedule, Instant now,
            PreparedRunCreation creation, RuntimeException failure) {
        if (failure instanceof RunParallelismConflictException conflict) { throw conflict; }
        if (failure != null) {
            log.error("schedule_run_create_failed schedule_id={}", schedule.getId(), failure);
            schedule.setLastRunStatus("failed_to_create");
            schedule.setLastLaunchErrorCode(failure instanceof ExternalGateScheduleBindingService.BindingException binding
                    ? binding.getErrorCode() : "SCHEDULE_RUN_CREATE_FAILED");
            schedule.setLastLaunchErrorMessage(launchErrorMessage(failure));
        } else {
            // Persistence errors escape the owning transaction: never commit partial Run creation.
            RunEntity run = creation.persist();
            schedule.setLastRunId(run.getId());
            schedule.setLastRunStatus(run.getStatus().name().toLowerCase(Locale.ROOT));
            schedule.setLastLaunchErrorCode(null);
            schedule.setLastLaunchErrorMessage(null);
            dispatchRunAfterCommit(run.getId());
        }
        schedule.setUpdatedAt(now);
    }

    private void markParallelismBlocked(RunScheduleEntity schedule, RunParallelismConflictException ex) {
        schedule.setLastRunStatus("failed_to_create");
        schedule.setLastLaunchErrorCode("SCHEDULE_RUN_PARALLELISM_BLOCKED");
        schedule.setLastLaunchErrorMessage(launchErrorMessage(ex));
    }

    private String launchErrorMessage(RuntimeException ex) {
        String message = TextUtil.trimToNull(ex.getMessage());
        if (message == null) {
            message = ex.getClass().getSimpleName();
        }
        return message.length() > 2000 ? message.substring(0, 2000) : message;
    }

    private void dispatchRunAfterCommit(UUID runId) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            executionStartUseCase.dispatchStartRun(runId);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                executionStartUseCase.dispatchStartRun(runId);
            }
        });
    }

    private CreateRunCommand toCreateRunCommand(RunScheduleEntity schedule, Instant scheduledFor) {
        return new CreateRunCommand(
                schedule.getProjectId(),
                schedule.getTargetBranch(),
                schedule.getFlowCanonicalName(),
                schedule.getFeatureRequest(),
                RunLaunchSource.SCHEDULE.apiValue(),
                schedule.getAiSessionMode() == null ? null : schedule.getAiSessionMode().apiValue(),
                schedule.getPublishMode() == null ? null : schedule.getPublishMode().name().toLowerCase(Locale.ROOT),
                schedule.getGateMode() == null ? null : schedule.getGateMode().name().toLowerCase(Locale.ROOT),
                schedule.getWorkBranch(),
                parseEnvJson(schedule.getEnvJson()),
                parseOutboundHooksJson(schedule.getOutboundHooksJson()),
                schedule.isDebugMode(),
                schedule.getId(),
                scheduledFor,
                parseStringListJson(schedule.getRepositoryAliasesJson()),
                parseStringMapJson(schedule.getRepositoryAliasMappingJson()),
                schedule.getFlowRepositoryAlias(),
                parseStringMapJson(schedule.getRepositoryBranchOverridesJson()),
                null,
                false,
                List.of(),
                List.of(),
                parseStringMapJson(schedule.getExternalGateBindingsJson()));
    }

    private Map<String, Object> parseEnvJson(String rawEnv) {
        if (rawEnv == null || rawEnv.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(rawEnv, MAP_TYPE);
        } catch (Exception ex) {
            throw new ValidationException("Failed to parse schedule env_json");
        }
    }

    private RunScheduleEntity getSchedule(UUID scheduleId) {
        return scheduleRepository.findById(scheduleId)
                .orElseThrow(() -> new NotFoundException("Run schedule not found: " + scheduleId));
    }

    private Project resolveProject(UUID projectId) {
        return projectRepository.findById(projectId)
                .orElseThrow(() -> new NotFoundException("Project not found: " + projectId));
    }

    private void validateCreateCommand(CreateRunScheduleCommand command) {
        if (command == null) throw new ValidationException("Request body is required");
        validateFieldLengths(command.cronExpr(), command.timezone(), command.flowCanonicalName(),
                command.targetBranch(), command.workBranch(), command.flowRepositoryAlias());
        createRunValidator.validateCreateRunCommand(new CreateRunCommand(
                command.projectId(),
                command.targetBranch(),
                command.flowCanonicalName(),
                command.featureRequest(),
                RunLaunchSource.SCHEDULE.apiValue(),
                command.aiSessionMode(),
                command.publishMode(),
                command.gateMode(),
                command.workBranch(),
                command.env(),
                command.outboundHooks(),
                command.debugMode(),
                null,
                null,
                command.repositoryAliases(),
                command.repositoryAliasMapping(),
                command.flowRepositoryAlias(),
                command.repositoryBranchOverrides(),
                null,
                false,
                List.of(),
                List.of(),
                Map.of()));
        parseCron(command.cronExpr());
        parseZone(command.timezone());
        resolveOverlapStrategy(command.overlapStrategy());
    }

    private RunScheduleOverlapStrategy resolveOverlapStrategy(String rawOverlapStrategy) {
        try {
            return RunScheduleOverlapStrategy.fromApiValue(TextUtil.normalize(rawOverlapStrategy));
        } catch (IllegalArgumentException ex) {
            throw new ValidationException(ex.getMessage());
        }
    }

    private String toOutboundHooksJson(List<RunOutboundHookEntry> hooks) {
        if (hooks == null || hooks.isEmpty()) {
            return "[]";
        }
        return jsonPayloads.toJson(hooks.stream()
                .filter(hook -> hook.hookId() != null)
                .map(hook -> Map.of("hook_id", hook.hookId().toString()))
                .toList());
    }

    private List<RunOutboundHookEntry> parseOutboundHooksJson(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(rawJson, OUTBOUND_HOOKS_TYPE).stream()
                    .map(item -> item.get("hook_id"))
                    .filter(value -> value != null && !value.isBlank())
                    .map(value -> new RunOutboundHookEntry(UUID.fromString(value)))
                    .toList();
        } catch (Exception ex) {
            throw new ValidationException("Failed to parse schedule outbound_hooks_json");
        }
    }

    private List<String> parseStringListJson(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(rawJson, STRING_LIST_TYPE);
        } catch (Exception ex) {
            throw new ValidationException("Failed to parse schedule repository_aliases_json");
        }
    }

    private Map<String, String> parseStringMapJson(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(rawJson, STRING_MAP_TYPE);
        } catch (Exception ex) {
            throw new ValidationException("Failed to parse schedule repository mapping json");
        }
    }

    private void validateFieldLengths(String cron, String timezone, String flow, String targetBranch,
            String workBranch, String flowRepositoryAlias) {
        validateLength("cron_expr", cron, 128);
        validateLength("timezone", timezone, 64);
        validateLength("flow_canonical_name", flow, 255);
        validateLength("target_branch", targetBranch, 255);
        validateLength("work_branch", workBranch, 255);
        validateLength("flow_repository_alias", flowRepositoryAlias, 64);
    }

    private void validateLength(String field, String raw, int maximum) {
        String value = TextUtil.trimToNull(raw);
        // PostgreSQL varchar limits count Unicode characters, not UTF-16 code units.
        if (value != null && value.codePointCount(0, value.length()) > maximum) {
            throw new ValidationException(field + " must contain at most " + maximum + " characters");
        }
    }

    private Instant requireNextFire(CronExpression cron, ZoneId zone, Instant now) {
        Instant next = computeNextFire(cron, zone, now);
        if (next == null) throw new ValidationException("cron_expr has no future occurrence");
        return next;
    }

    private CronExpression parseCron(String rawCronExpr) {
        String cronExpr = normalizeCron(rawCronExpr);
        try {
            return CronExpression.parse(cronExpr);
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Invalid cron_expr: " + cronExpr);
        }
    }

    private String normalizeCron(String rawCronExpr) {
        String cronExpr = TextUtil.trimToNull(rawCronExpr);
        if (cronExpr == null) {
            throw new ValidationException("cron_expr is required");
        }
        return cronExpr;
    }

    private ZoneId parseZone(String rawTimezone) {
        String timezone = TextUtil.trimToNull(rawTimezone);
        if (timezone == null) {
            throw new ValidationException("timezone is required");
        }
        try {
            return ZoneId.of(timezone);
        } catch (Exception ex) {
            throw new ValidationException("Invalid timezone: " + timezone);
        }
    }

    private Instant computeNextFire(String cronExpr, String timezone, Instant now) {
        return computeNextFire(parseCron(cronExpr), parseZone(timezone), now);
    }

    private Instant computeNextFire(CronExpression cron, ZoneId zone, Instant now) {
        ZonedDateTime current = ZonedDateTime.ofInstant(now, zone);
        ZonedDateTime next = cron.next(current);
        return next == null ? null : next.toInstant();
    }

    private boolean hasActiveRun(UUID scheduleId) {
        return runRepository.existsActiveByScheduleIdAndStatuses(scheduleId, RunStatus.scheduleOverlapBlockingStatuses());
    }

    private String normalizeWorkBranch(String rawWorkBranch, String targetBranch) {
        String workBranch = TextUtil.trimToNull(rawWorkBranch);
        if (workBranch == null) {
            return null;
        }
        if (workBranch.equals(targetBranch)) {
            throw new ValidationException("work_branch must differ from target_branch");
        }
        return workBranch;
    }
}
