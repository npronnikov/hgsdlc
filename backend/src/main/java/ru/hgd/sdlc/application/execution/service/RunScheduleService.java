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
import ru.hgd.sdlc.application.execution.port.in.ExecutionStartUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.result.ScheduleLaunchOutcome;
import ru.hgd.sdlc.application.execution.result.ScheduleTriggerOutcome;
import ru.hgd.sdlc.application.shared.security.SecretRedactor;
import ru.hgd.sdlc.application.execution.support.CreateRunValidator;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.shared.validation.ViolationWire;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.shared.validation.CatalogStorageRules;
import ru.hgd.sdlc.application.shared.validation.ViolationCollector;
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
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.ValidationViolation;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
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
    private final RunScheduleOutcomeTxService outcomeTxService;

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
            RunScheduleOutcomeTxService outcomeTxService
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
        this.outcomeTxService = outcomeTxService;
    }

    @Transactional
    public RunScheduleEntity create(CreateRunScheduleCommand command, User user) {
        validateCreateCommand(command);
        String cronExpr = normalizeCron(command.cronExpr());
        ZoneId zoneId = parseZone(command.timezone());
        CronExpression cron = parseCron(cronExpr);
        Instant now = clockPort.now();
        Instant nextFireAt = computeNextFire(cron, zoneId, now);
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
        scmProviderUsageService.validateProjectPublishMode(resolveProject(command.projectId()), publishMode);
        RunGateMode gateMode = createRunValidator.resolveGateMode(command.gateMode());
        Instant now = clockPort.now();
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
        schedule.setLastLaunchErrorJson(null);
        schedule.setDebugMode(Boolean.TRUE.equals(command.debugMode()));
        schedule.setCronExpr(cronExpr);
        schedule.setTimezone(zoneId.getId());
        schedule.setOverlapStrategy(resolveOverlapStrategy(command.overlapStrategy()));
        schedule.setQueueOnePending(false);
        schedule.setNextFireAt(computeNextFire(cronExpr, zoneId.getId(), now));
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
        externalGateBindings.validateStored(schedule.getProjectId(), schedule.getFlowCanonicalName(),
                parseStringMapJson(schedule.getExternalGateBindingsJson()));
        if (schedule.getStatus() == RunScheduleStatus.ACTIVE) {
            return schedule;
        }
        Instant now = clockPort.now();
        schedule.setStatus(RunScheduleStatus.ACTIVE);
        schedule.setNextFireAt(computeNextFire(schedule.getCronExpr(), schedule.getTimezone(), now));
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

    public ScheduleTriggerOutcome triggerNow(UUID scheduleId) {
        RunScheduleEntity schedule = getSchedule(scheduleId);
        if (schedule.getStatus() != RunScheduleStatus.ACTIVE) {
            throw new ValidationException("Schedule is paused");
        }
        Instant now = clockPort.now();
        ScheduleLaunchOutcome outcome = attemptLaunch(schedule, now);
        RunScheduleEntity saved = recordOutcome(schedule, outcome, now);
        if (outcome.created() && outcome.runId() != null) {
            dispatchRunAfterCommit(outcome.runId());
        }
        return new ScheduleTriggerOutcome(saved, outcome);
    }

    public RunScheduleEntity dispatchDueSchedule(UUID scheduleId, Instant now) {
        RunScheduleEntity schedule = getSchedule(scheduleId);
        if (schedule.getStatus() != RunScheduleStatus.ACTIVE) {
            return schedule;
        }
        Instant window = schedule.getNextFireAt() == null ? now : schedule.getNextFireAt();
        if (schedule.getNextFireAt() != null && schedule.getNextFireAt().isAfter(now)) {
            return schedule;
        }

        return switch (schedule.getOverlapStrategy()) {
            case SKIP -> dispatchSkip(schedule, now, window);
            case QUEUE_ONE -> dispatchQueueOne(schedule, now, window);
            case START_ANYWAY -> dispatchStartAnyway(schedule, now, window);
        };
    }

    private RunScheduleEntity dispatchSkip(RunScheduleEntity schedule, Instant now, Instant window) {
        Instant nextFireAt = computeNextFire(schedule.getCronExpr(), schedule.getTimezone(), now);
        if (hasActiveRun(schedule.getId())) {
            return outcomeTxService.advance(schedule, window, nextFireAt, schedule.isQueueOnePending(), now);
        }
        schedule = outcomeTxService.advance(schedule, window, nextFireAt, false, now);
        ScheduleLaunchOutcome outcome = attemptLaunch(schedule, window);
        RunScheduleEntity saved = recordOutcome(schedule, outcome, now);
        dispatchIfCreated(outcome);
        return saved;
    }

    private RunScheduleEntity dispatchQueueOne(RunScheduleEntity schedule, Instant now, Instant window) {
        if (hasActiveRun(schedule.getId())) {
            return outcomeTxService.advance(schedule, window, schedule.getNextFireAt(), true, now);
        }
        Instant scheduledFor = schedule.isQueueOnePending() ? now : window;
        schedule = outcomeTxService.advance(schedule, window,
                computeNextFire(schedule.getCronExpr(), schedule.getTimezone(), now), false, now);
        ScheduleLaunchOutcome outcome = attemptLaunch(schedule, scheduledFor);
        RunScheduleEntity saved = recordOutcome(schedule, outcome, now);
        dispatchIfCreated(outcome);
        return saved;
    }

    private RunScheduleEntity dispatchStartAnyway(RunScheduleEntity schedule, Instant now, Instant window) {
        schedule = outcomeTxService.advance(schedule, window,
                computeNextFire(schedule.getCronExpr(), schedule.getTimezone(), now), false, now);
        ScheduleLaunchOutcome outcome = attemptLaunch(schedule, window);
        RunScheduleEntity saved = recordOutcome(schedule, outcome, now);
        dispatchIfCreated(outcome);
        return saved;
    }

    private void dispatchIfCreated(ScheduleLaunchOutcome outcome) {
        if (outcome != null && outcome.created() && outcome.runId() != null) {
            dispatchRunAfterCommit(outcome.runId());
        }
    }

    /**
     * Фиксация исхода в отдельной транзакции (design §6). Конфликт/сбой фиксации
     * диагностик не повторяет createRun и не превращает отказ в success: исход
     * остаётся достоверным в ответе, сбой логируется отдельно. Окно уже зафиксировано
     * до launch, поэтому сбой diagnostics не оставляет его доступным следующему тику.
     */
    private RunScheduleEntity recordOutcome(RunScheduleEntity schedule,
                                            ScheduleLaunchOutcome outcome,
                                            Instant now) {
        try {
            RunScheduleEntity saved = outcomeTxService.record(schedule, outcome, now);
            if (saved != null) {
                return saved;
            }
            log.warn("schedule_row_missing_on_outcome_record scheduleId={}", schedule.getId());
        } catch (RuntimeException diagEx) {
            log.error("schedule_diagnostics_persist_failed scheduleId={} outcome={}",
                    schedule.getId(), outcome.created() ? "created" : "failed", diagEx);
        }
        return applyOutcomeInMemory(schedule, outcome, now);
    }

    private RunScheduleEntity applyOutcomeInMemory(RunScheduleEntity schedule,
                                                   ScheduleLaunchOutcome outcome,
                                                   Instant now) {
        if (outcome != null) {
            if (outcome.created()) {
                schedule.setLastRunId(outcome.runId());
                schedule.setLastRunStatus(outcome.runStatus());
                schedule.setLastLaunchErrorCode(null);
                schedule.setLastLaunchErrorJson(null);
            } else {
                schedule.setLastRunStatus("failed_to_create");
                schedule.setLastLaunchErrorCode(outcome.errorCode());
                schedule.setLastLaunchErrorJson(outcome.errorJson());
            }
        }
        schedule.setUpdatedAt(now);
        return schedule;
    }

    /**
     * Одна попытка createRun вне транзакции расписания: отказ не откатывает и не
     * мутирует schedule — только достоверный {@link ScheduleLaunchOutcome} с
     * безопасной публичной причиной.
     */
    private ScheduleLaunchOutcome attemptLaunch(RunScheduleEntity schedule, Instant scheduledFor) {
        try {
            externalGateBindings.validateStored(schedule.getProjectId(), schedule.getFlowCanonicalName(),
                    parseStringMapJson(schedule.getExternalGateBindingsJson()));
            RunEntity run = executionStartUseCase.createRun(toCreateRunCommand(schedule, scheduledFor), null);
            return ScheduleLaunchOutcome.created(run.getId(), run.getStatus().name().toLowerCase(Locale.ROOT));
        } catch (ExternalGateScheduleBindingService.BindingException ex) {
            return ScheduleLaunchOutcome.failed(ex.getErrorCode(), safeErrorJson(ex.getErrorCode(), ex.getMessage(), ex));
        } catch (ValidationException ex) {
            return ScheduleLaunchOutcome.failed("validation_error", safeErrorJson("validation_error", ex.getMessage(), ex));
        } catch (ConflictException ex) {
            return ScheduleLaunchOutcome.failed("conflict", safeErrorJson("conflict", ex.getMessage(), ex));
        } catch (NotFoundException ex) {
            return ScheduleLaunchOutcome.failed("not_found", safeErrorJson("not_found", ex.getMessage(), ex));
        } catch (RuntimeException ex) {
            log.error("schedule_run_create_failed scheduleId={}", schedule.getId(), ex);
            return ScheduleLaunchOutcome.failed("SCHEDULE_RUN_CREATE_FAILED",
                    safeErrorJson("SCHEDULE_RUN_CREATE_FAILED", "Scheduled run could not be created", ex));
        }
    }

    /**
     * Safe error projection для last_launch_error_json: публичный code +
     * redacted/truncated message + violations (форма как в error envelope).
     * Технические причины в message не попадают — только серверный лог.
     */
    private String safeErrorJson(String code, String message, RuntimeException ex) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("code", code);
        String safeMessage = message == null || message.isBlank()
                ? "Scheduled run could not be created"
                : SecretRedactor.redact(TextUtil.truncate(message, 512));
        payload.put("message", safeMessage);
        if (ex instanceof ValidationException validation) {
            List<ValidationViolation> violations = validation.getViolations();
            if (violations != null && !violations.isEmpty()) {
                payload.put("violations", ViolationWire.wire(violations));
            } else if (validation.getErrors() != null && !validation.getErrors().isEmpty()) {
                payload.put("errors", validation.getErrors().stream().map(SecretRedactor::redact).toList());
            }
        }
        try {
            return SecretRedactor.redactJson(objectMapper.writeValueAsString(payload));
        } catch (Exception jsonEx) {
            return "{\"code\":\"" + code + "\",\"message\":\"Scheduled run could not be created\"}";
        }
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
        // V10: лимиты колонок расписания — до parseCron/zone и любых side effects.
        ViolationCollector storage = new ViolationCollector();
        CatalogStorageRules.text(storage, "/cron_expr", "cron_expr", command.cronExpr(), 128);
        CatalogStorageRules.text(storage, "/timezone", "timezone", command.timezone(), 64);
        CatalogStorageRules.text(storage, "/flow_canonical_name", "flow_canonical_name",
                command.flowCanonicalName(), 255);
        CatalogStorageRules.text(storage, "/flow_repository_alias", "flow_repository_alias",
                command.flowRepositoryAlias(), 64);
        storage.throwIfAny();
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
