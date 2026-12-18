package ru.hgd.sdlc.application.execution.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import org.springframework.scheduling.support.CronExpression;
import ru.hgd.sdlc.application.execution.command.CreateRunCommand;
import ru.hgd.sdlc.application.execution.command.CreateRunScheduleCommand;
import ru.hgd.sdlc.application.execution.command.RunOutboundHookEntry;
import ru.hgd.sdlc.application.execution.exception.RunModelException;
import ru.hgd.sdlc.application.execution.exception.RunParallelismConflictException;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.RunWakeUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunScheduleRepository;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunScheduleState;
import ru.hgd.sdlc.application.execution.port.out.ScheduleLeadership;
import ru.hgd.sdlc.application.execution.port.out.ScheduledRunPreparation;
import ru.hgd.sdlc.application.execution.support.CreateRunValidator;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.idempotency.IdempotencyService;
import ru.hgd.sdlc.application.idempotency.OperationGateway;
import ru.hgd.sdlc.application.idempotency.port.out.IdempotencyRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.ScmProviderUsageService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateScheduleBindingService;
import ru.hgd.sdlc.application.shared.port.out.ClockPort;
import ru.hgd.sdlc.application.shared.port.out.IdentityPort;
import ru.hgd.sdlc.application.useractivity.model.UserActivityRecord;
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
import ru.hgd.sdlc.domain.idempotency.IdempotencyRecord;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ForbiddenException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;
import ru.hgd.sdlc.domain.useractivity.ActivityResult;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

@Service
public class RunScheduleService {
    private static final Logger log = LoggerFactory.getLogger(RunScheduleService.class);
    /** Предел текста последней ошибки запуска в самой строке расписания. */
    private static final int LAST_ERROR_COLUMN = 2000;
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
    private final ScheduledRunPreparation runPreparation;
    private final RunWakeUseCase runWorkers;
    private final CreateRunValidator createRunValidator;
    private final JsonPayloads jsonPayloads;
    private final ObjectMapper objectMapper;
    private final ClockPort clockPort;
    private final IdentityPort identityPort;
    private final ProjectRepository projectRepository;
    private final ScmProviderUsageService scmProviderUsageService;
    private final ExternalGateScheduleBindingService externalGateBindings;
    private final org.springframework.transaction.support.TransactionTemplate finalization;
    @Autowired
    private RuntimeStartupAdmission startupAdmission;
    // Внедрение полем, как у startupAdmission: сервис собирается вручную в юнит-тестах без контекста
    @Autowired(required = false)
    private ru.hgd.sdlc.application.useractivity.service.UserActivityRecorder activityRecorder;
    @Autowired(required = false)
    private OwnedRunScheduleState ownedCalendar;
    @Autowired(required = false)
    private ru.hgd.sdlc.application.useractivity.port.out.ActivityRequestContextPort requestContext;
    @Autowired
    private OperationGateway operations;
    @Autowired
    private IdempotencyService idempotency;
    @Autowired
    private IdempotencyRepository receipts;
    @Autowired
    private AuthorizationService authorization;

    public RunScheduleService(
            ExecutionRunScheduleRepository scheduleRepository,
            ExecutionRunRepository runRepository,
            ScheduledRunPreparation runPreparation,
            CreateRunValidator createRunValidator,
            JsonPayloads jsonPayloads,
            ObjectMapper objectMapper,
            ClockPort clockPort,
            IdentityPort identityPort,
            ProjectRepository projectRepository,
            ScmProviderUsageService scmProviderUsageService,
            ExternalGateScheduleBindingService externalGateBindings,
            org.springframework.transaction.PlatformTransactionManager transactionManager,
            RunWakeUseCase runWorkers
    ) {
        this.scheduleRepository = scheduleRepository;
        this.runRepository = runRepository;
        this.runPreparation = runPreparation;
        this.runWorkers = runWorkers;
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
        Instant now = scheduleClock();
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
        Instant now = scheduleClock();
        Instant nextFireAt = requireNextFire(parseCron(cronExpr), zoneId, now);
        scmProviderUsageService.validateProjectPublishMode(resolveProject(command.projectId()), publishMode);
        schedule = scheduleRepository.findByIdForUpdate(scheduleId)
                .orElseThrow(() -> new NotFoundException("Run schedule not found: " + scheduleId));
        RunScheduleEntity current = schedule;
        schedule = current.toBuilder().build();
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
        schedule.setDebugMode(Boolean.TRUE.equals(command.debugMode()));
        schedule.setCronExpr(cronExpr);
        schedule.setTimezone(zoneId.getId());
        schedule.setOverlapStrategy(resolveOverlapStrategy(command.overlapStrategy()));
        if (configuration(schedule).equals(configuration(current))) { return current; }
        schedule.setLastLaunchErrorCode(null);
        schedule.setLastLaunchErrorMessage(null);
        schedule.setQueueOnePending(false);
        if (ownedCalendar != null) {
            ownedCalendar.setPendingFire(scheduleId, null);
        }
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
        schedule.setUpdatedAt(scheduleClock());
        return scheduleRepository.save(schedule);
    }

    @Transactional
    public RunScheduleEntity resume(UUID scheduleId) {
        RunScheduleEntity schedule = getSchedule(scheduleId);
        Instant now = scheduleClock();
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

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RunScheduleEntity triggerNow(UUID scheduleId, String clientKey, User actor) {
        if (ownedCalendar == null) {
            return triggerNow(scheduleId);
        }
        String key = clientKey == null ? UUID.randomUUID().toString() : clientKey;
        validateLength("Idempotency-Key", key, 128);
        var request = new OperationGateway.Request<>(key, "run_schedule_trigger:" + actor.getId() + ":" + scheduleId,
                idempotency.hashPayload(Map.of("scheduleId", scheduleId)), RunScheduleEntity.class);

        var prepared = new AtomicReference<ScheduleLaunch>();
        // отказ, который служба уже записала (пауза), перехватчик HTTP не повторяет
        var recorded = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            return operations.commandPrepared(request, () -> authorization.requireScheduleOperate(scheduleId, actor), () -> {
                if (startupAdmission != null) startupAdmission.requireReady();
                RunScheduleEntity snapshot = getSchedule(scheduleId);
                ScheduleLaunch launch = prepareLaunch(snapshot, ownedCalendar.now(),
                        snapshot.getStatus() != RunScheduleStatus.ACTIVE);
                prepared.set(launch);
                return launch;
            }, launch -> {
                lockProject(launch.snapshot());
                var persistRun = launch.lockWorkerCandidates();
                var current = scheduleRepository.findByIdForUpdate(scheduleId)
                        .orElseThrow(() -> new NotFoundException("Run schedule not found: " + scheduleId));
                return new LockedSchedule(current, persistRun);
            }, (locked, launch) -> {
                RunScheduleEntity schedule = locked.schedule();
                if (schedule.getStatus() != RunScheduleStatus.ACTIVE) {
                    recordRejectedTrigger(schedule);
                    recorded.set(true);
                    throw new ValidationException("Schedule is paused");
                }
                if (!sameVersion(launch.snapshot(), schedule)) {
                    throw new ConflictException("Schedule changed during launch preparation");
                }
                if (isRetryableLaunchFailure(launch.failure())) {
                    throw launch.failure();
                }
                launchAndMark(schedule, locked.persistRun(), launch.failure(), true, true);
                schedule.setUpdatedAt(ownedCalendar.now());
                return new OperationGateway.Response<>(200, scheduleRepository.saveAndFlush(schedule));
            }).body();
        } catch (RuntimeException failure) {
            // запуск не создан, запрос закончился отказом (исполнитель недоступен, расписание изменилось за подготовкой):
            // как и на прежнем пути, событие должно остаться; отказ в доступе пишет перехватчик
            if (prepared.get() != null && !recorded.get() && !(failure instanceof ForbiddenException)
                    && !(failure instanceof NotFoundException)) {
                RunScheduleEntity schedule = prepared.get().snapshot();
                markCreationFailed(schedule, failure, true);
                recordTriggerFailure(schedule, "run.launch_failed", schedule.getLastLaunchErrorCode(),
                        schedule.getLastLaunchErrorMessage());
            }
            throw failure;
        } finally {
            if (prepared.get() != null) prepared.get().close();
        }
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void dispatchOwnedDueSchedule(UUID scheduleId, ScheduleLeadership leadership) {
        if (startupAdmission != null) startupAdmission.requireReady();
        RunScheduleEntity snapshot = scheduleRepository.findById(scheduleId).orElse(null);
        if (snapshot == null || snapshot.getStatus() != RunScheduleStatus.ACTIVE) {
            return;
        }
        Instant pending = ownedCalendar.pendingFire(scheduleId);
        Instant fireAt = firstFire(pending, dueWindow(snapshot, ownedCalendar.now()));
        if (fireAt == null) {
            return;
        }
        try (ScheduleLaunch launch = prepareLaunch(snapshot, fireAt, overlapBlocks(snapshot))) {
            finalization.executeWithoutResult(status -> finalizeOwnedSchedule(launch, leadership, pending, fireAt));
        }
    }

    private void finalizeOwnedSchedule(ScheduleLaunch launch, ScheduleLeadership leadership, Instant pending,
            Instant fireAt) {
        RunScheduleEntity snapshot = launch.snapshot();
        if (projectRepository.lockById(snapshot.getProjectId()).isEmpty()) {
            return;
        }
        leadership.lockElection();
        var persistRun = launch.lockWorkerCandidates();
        if (!leadership.lockCurrentLeader()) {
            return;
        }
        UUID scheduleId = snapshot.getId();
        RunScheduleEntity schedule = scheduleRepository.findByIdForUpdate(scheduleId).orElse(null);
        if (schedule == null || schedule.getStatus() != RunScheduleStatus.ACTIVE || !sameVersion(snapshot, schedule)
                || !leadership.isCurrentLeader() || !Objects.equals(pending, ownedCalendar.pendingFire(scheduleId))) {
            return;
        }
        Instant now = ownedCalendar.now();
        Instant window = dueWindow(schedule, now);
        if (!fireAt.equals(firstFire(pending, window))) {
            return;
        }

        String key = fireAt.truncatedTo(ChronoUnit.MICROS).toString();
        String scope = "run_schedule_cron:" + scheduleId;
        boolean replay = receipts.findByIdempotencyKeyAndScope(key, scope).isPresent();
        LaunchResult result = LaunchResult.CREATED;
        if (!replay) {
            if (launch.waitForOverlap() || overlapBlocks(schedule)) {
                result = LaunchResult.BLOCKED;
                // срабатывание не создало запуск: строка та же, что у срабатывания по таймеру прежнего пути
                recordLaunchNotCreated(schedule, false, "run.launch_blocked", "SCHEDULE_RUN_PARALLELISM_BLOCKED",
                        launchBlockedMessage(true));
            } else {
                if (isRetryableLaunchFailure(launch.failure())) {
                    return;
                }
                result = launchAndMark(schedule, persistRun, launch.failure(),
                        schedule.getOverlapStrategy() == RunScheduleOverlapStrategy.START_ANYWAY, false);
                if (result == LaunchResult.CREATED) {
                    recordCalendarLaunch(schedule, scope, key, now);
                }
            }
        }
        Instant nextPending = schedule.getOverlapStrategy() == RunScheduleOverlapStrategy.QUEUE_ONE
                && result == LaunchResult.BLOCKED ? fireAt : null;
        if (!Objects.equals(nextPending, pending)) {
            ownedCalendar.setPendingFire(scheduleId, nextPending);
        }
        schedule.setQueueOnePending(nextPending != null);
        if (window != null) {
            consumeWindow(schedule, window, now);
        }
        if (window != null || !Objects.equals(nextPending, pending) || result != LaunchResult.BLOCKED) {
            schedule.setUpdatedAt(now);
            scheduleRepository.save(schedule);
        }
    }

    private void recordCalendarLaunch(RunScheduleEntity schedule, String scope, String key, Instant now) {
        var receipt = IdempotencyRecord.builder()
                .id(UUID.randomUUID())
                .idempotencyKey(key)
                .scope(scope)
                .requestHash(idempotency.hashPayload(Map.of("scheduleId", schedule.getId(), "scheduledFor", key)))
                .createdAt(now)
                .build();
        if (!receipts.reserveInCurrentTransaction(receipt)) {
            throw new ConflictException("Calendar occurrence already accepted");
        }
        receipt.setResponseJson(jsonPayloads.toJson(Map.of("run_id", schedule.getLastRunId())));
        receipt.setCompletedAt(now);
        receipts.completeOperation(receipt, 200);
    }

    private ScheduleLaunch prepareLaunch(RunScheduleEntity snapshot, Instant fireAt, boolean waitForOverlap) {
        if (waitForOverlap) {
            return new ScheduleLaunch(snapshot, null, null, true);
        }
        try {
            externalGateBindings.validateStored(snapshot.getProjectId(), snapshot.getFlowCanonicalName(),
                    parseStringMapJson(snapshot.getExternalGateBindingsJson()));
            var creation = runPreparation.prepareRun(toCreateRunCommand(snapshot, fireAt), null);
            return new ScheduleLaunch(snapshot, creation, null, false);
        } catch (RuntimeException failure) {
            return new ScheduleLaunch(snapshot, null, failure, false);
        }
    }

    private boolean overlapBlocks(RunScheduleEntity schedule) {
        return schedule.getOverlapStrategy() != RunScheduleOverlapStrategy.START_ANYWAY && hasActiveRun(schedule.getId());
    }

    private static boolean sameVersion(RunScheduleEntity snapshot, RunScheduleEntity current) {
        return current.getResourceVersion() == snapshot.getResourceVersion()
                && current.getProjectId().equals(snapshot.getProjectId());
    }

    private void lockProject(RunScheduleEntity snapshot) {
        if (projectRepository.lockById(snapshot.getProjectId()).isEmpty()) {
            throw new NotFoundException("Project not found: " + snapshot.getProjectId());
        }
    }

    private static Instant dueWindow(RunScheduleEntity schedule, Instant now) {
        Instant next = schedule.getNextFireAt();
        return next != null && !next.isAfter(now) ? next : null;
    }

    private static Instant firstFire(Instant pending, Instant window) {
        return pending == null || (window != null && window.isBefore(pending)) ? window : pending;
    }

    private Instant scheduleClock() {
        return ownedCalendar == null ? clockPort.now() : ownedCalendar.now();
    }

    private static boolean isRetryableLaunchFailure(RuntimeException failure) {
        return failure instanceof RunWorkerUnavailableException || failure instanceof DataAccessException
                || failure instanceof RunModelException model
                && "CODING_AGENT_MODEL_CATALOG_UNAVAILABLE".equals(model.getErrorCode());
    }

    private record LockedSchedule(RunScheduleEntity schedule, Supplier<RunEntity> persistRun) {}

    private record ScheduleLaunch(RunScheduleEntity snapshot, PreparedRunCreation creation, RuntimeException failure,
                                  boolean waitForOverlap) implements AutoCloseable {
        Supplier<RunEntity> lockWorkerCandidates() {
            return creation == null ? null : creation.persistenceWithLockedWorkers();
        }

        @Override
        public void close() {
            if (creation != null) creation.close();
        }
    }

    private RunScheduleEntity dispatchPrepared(UUID scheduleId, Instant now, boolean trigger) {
        if (startupAdmission != null) startupAdmission.requireReady();
        RunScheduleEntity snapshot = getSchedule(scheduleId);
        if (snapshot.getStatus() != RunScheduleStatus.ACTIVE) {
            if (trigger) {
                recordRejectedTrigger(snapshot);
                throw new ValidationException("Schedule is paused");
            }
            return snapshot;
        }
        boolean due = snapshot.getNextFireAt() == null || !snapshot.getNextFireAt().isAfter(now);
        if (!trigger && !due && !snapshot.isQueueOnePending()) { return snapshot; }
        Instant window = due ? (snapshot.getNextFireAt() == null ? now : snapshot.getNextFireAt()) : null;
        PreparedRunCreation prepared = null;
        RuntimeException preparationFailure = null;
        boolean overlapped = !trigger && snapshot.getOverlapStrategy() != RunScheduleOverlapStrategy.START_ANYWAY;
        boolean activeRun = overlapped && hasActiveRun(scheduleId);
        boolean wait = activeRun || (overlapped && snapshot.getOverlapStrategy() == RunScheduleOverlapStrategy.QUEUE_ONE
                && !runPreparation.canAcceptStart());
        if (!wait) {
            try {
                externalGateBindings.validateStored(snapshot.getProjectId(), snapshot.getFlowCanonicalName(),
                        parseStringMapJson(snapshot.getExternalGateBindingsJson()));
                prepared = runPreparation.prepareRun(toCreateRunCommand(snapshot,
                        trigger || snapshot.isQueueOnePending() ? now : window), null);
            } catch (RuntimeException ex) { preparationFailure = ex; }
        }
        final PreparedRunCreation creation = prepared;
        final RuntimeException failure = preparationFailure;
        try {
            return finalization.execute(status -> {
                projectRepository.lockById(snapshot.getProjectId());
                var persistRun = creation == null ? null : creation.persistenceWithLockedWorkers();
                RunScheduleEntity schedule = scheduleRepository.findByIdForUpdate(scheduleId).orElse(null);
                if (schedule == null) { return null; }
                if (schedule.getResourceVersion() != snapshot.getResourceVersion()
                        || schedule.getStatus() != RunScheduleStatus.ACTIVE) { return schedule; }
                if (trigger) {
                    launchAndMark(schedule, persistRun, failure, true, true);
                    schedule.setUpdatedAt(now);
                    return scheduleRepository.save(schedule);
                }
                boolean stillActive = schedule.getOverlapStrategy() != RunScheduleOverlapStrategy.START_ANYWAY
                        && hasActiveRun(scheduleId);
                boolean blocked = wait || stillActive;
                LaunchResult result = blocked ? LaunchResult.BLOCKED
                        : launchAndMark(schedule, persistRun, failure,
                        schedule.getOverlapStrategy() == RunScheduleOverlapStrategy.START_ANYWAY, false);
                if (result == LaunchResult.BLOCKED && blocked) {
                    recordLaunchNotCreated(schedule, false, "run.launch_blocked", "SCHEDULE_RUN_PARALLELISM_BLOCKED",
                            launchBlockedMessage(activeRun || stillActive));
                }
                boolean pending = schedule.getOverlapStrategy() == RunScheduleOverlapStrategy.QUEUE_ONE
                        && result == LaunchResult.BLOCKED;
                boolean changed = pending != schedule.isQueueOnePending() || window != null
                        || result != LaunchResult.BLOCKED;
                schedule.setQueueOnePending(pending);
                if (window != null) { consumeWindow(schedule, window, now); }
                if (!changed) { return schedule; }
                schedule.setUpdatedAt(now);
                return scheduleRepository.save(schedule);
            });
        } catch (RuntimeException ex) {
            // The owning transaction has ended. A separate transaction resolves an uncertain commit
            // under the same project lock before recording a known, terminal creation failure.
            return finalization.execute(status -> {
                projectRepository.lockById(snapshot.getProjectId());
                RunScheduleEntity current = scheduleRepository.findByIdForUpdate(scheduleId).orElse(null);
                if (creation != null && creation.runId() != null && runRepository.findById(creation.runId()).isPresent()) {
                    log.error("schedule_finalize_failed_after_commit schedule_id={}", scheduleId, ex);
                    return current;
                }
                if (current == null || current.getResourceVersion() != snapshot.getResourceVersion()
                        || current.getStatus() != RunScheduleStatus.ACTIVE) { return current; }
                markCreationFailed(current, ex, trigger);
                if (!trigger) {
                    current.setQueueOnePending(false);
                    if (window != null) { consumeWindow(current, window, now); }
                }
                current.setUpdatedAt(now);
                return scheduleRepository.save(current);
            });
        } finally {
            if (prepared != null) { prepared.close(); }
        }
    }

    private void consumeWindow(RunScheduleEntity schedule, Instant window, Instant now) {
        schedule.setLastFireAt(window);
        schedule.setNextFireAt(computeNextFire(schedule.getCronExpr(), schedule.getTimezone(), now));
    }

    private enum LaunchResult { CREATED, BLOCKED, FAILED }

    /** Срабатывание не создаёт запуск по одной из двух причин: не закончился прошлый запуск или занят исполнитель. */
    private static String launchBlockedMessage(boolean activeRun) {
        return activeRun ? "Another run of this schedule is still active"
                : "Executor has no free capacity for the queued run";
    }

    private LaunchResult launchAndMark(RunScheduleEntity schedule, Supplier<RunEntity> persistRun,
            RuntimeException failure, boolean reportBlock, boolean manual) {
        try {
            if (failure != null) { throw failure; }
            RunEntity run = persistRun.get();
            if (manual) { recordManualLaunch(schedule, run); } else { recordScheduledLaunch(schedule, run); }
            schedule.setLastRunId(run.getId());
            schedule.setLastRunStatus(run.getStatus().name().toLowerCase(Locale.ROOT));
            schedule.setLastLaunchErrorCode(null);
            schedule.setLastLaunchErrorMessage(null);
            runWorkers.wakeAfterCommit(run.getId());
            return LaunchResult.CREATED;
        } catch (RunParallelismConflictException ex) {
            String message = launchErrorMessage(ex);
            if (reportBlock) {
                schedule.setLastLaunchErrorCode("SCHEDULE_RUN_PARALLELISM_BLOCKED");
                schedule.setLastLaunchErrorMessage(TextUtil.truncate(message, LAST_ERROR_COLUMN));
            }
            recordLaunchNotCreated(schedule, manual, "run.launch_blocked", "SCHEDULE_RUN_PARALLELISM_BLOCKED", message);
            return LaunchResult.BLOCKED;
        } catch (RuntimeException ex) {
            if (failure == null) { throw ex; } // Roll back all persistence before writing diagnostics.
            markCreationFailed(schedule, ex, manual);
            return LaunchResult.FAILED;
        }
    }

    /**
     * Запуск по расписанию относится к автору расписания, а не к системной учётной записи.
     * Событие пишется после коммита этой транзакции; сбой журнала не мешает запуску.
     */
    private void recordScheduledLaunch(RunScheduleEntity schedule, RunEntity run) {
        if (activityRecorder == null) { return; }
        try {
            activityRecorder.record(ru.hgd.sdlc.application.useractivity.model.UserActivityRecord.builder()
                    .type(ru.hgd.sdlc.domain.useractivity.UserActivityType.SCHEDULER_MUTATION)
                    .action("run.launched")
                    .userId(schedule.getCreatedBy())
                    .onBehalfOf("system")
                    .scheduled(true)
                    .entityType("run")
                    .entityId(run.getId().toString())
                    .entityTitle(schedule.getFlowCanonicalName())
                    .projectId(schedule.getProjectId())
                    .details(Map.of(
                            "schedule_id", schedule.getId().toString(),
                            "flow", schedule.getFlowCanonicalName(),
                            "target_branch", schedule.getTargetBranch()))
                    .build());
        } catch (RuntimeException auditFailure) {
            log.warn("schedule_launch_activity_record_failed schedule_id={}", schedule.getId(), auditFailure);
        }
    }

    /**
     * Ручной запуск — действие человека, а не планировщика: событие относится к пользователю
     * (актёра рекордер берёт из запроса) и ссылается на созданный запуск.
     */
    private void recordManualLaunch(RunScheduleEntity schedule, RunEntity run) {
        if (activityRecorder == null) { return; }
        try {
            activityRecorder.record(ru.hgd.sdlc.application.useractivity.model.UserActivityRecord.builder()
                    .type(ru.hgd.sdlc.domain.useractivity.UserActivityType.USER_MUTATION)
                    .action("run_schedules.trigger")
                    .entityType("run")
                    .entityId(run.getId().toString())
                    .entityTitle(schedule.getFlowCanonicalName())
                    .projectId(schedule.getProjectId())
                    .details(Map.of(
                            "schedule_id", schedule.getId().toString(),
                            "flow", schedule.getFlowCanonicalName(),
                            "target_branch", schedule.getTargetBranch()))
                    .build());
        } catch (RuntimeException auditFailure) {
            log.warn("schedule_manual_launch_activity_record_failed schedule_id={}", schedule.getId(), auditFailure);
        }
    }

    /**
     * Срабатывание, не создавшее запуск: относиться событие может только к расписанию — запуска нет.
     * Причина та же, что попадает в диагностику расписания.
     */
    private void recordLaunchNotCreated(RunScheduleEntity schedule, boolean manual, String action, String errorCode,
            String errorMessage) {
        if (activityRecorder == null) { return; }
        try {
            activityRecorder.record(launchNotCreated(schedule, manual, action, errorCode, errorMessage));
        } catch (RuntimeException auditFailure) {
            log.warn("schedule_launch_activity_record_failed schedule_id={}", schedule.getId(), auditFailure);
        }
    }

    /**
     * Отклонённый ручной запуск: запрос заканчивается исключением, и событие после коммита
     * в его области видимости не дождётся коммита — пишется независимо от запроса.
     */
    private void recordRejectedTrigger(RunScheduleEntity schedule) {
        recordTriggerFailure(schedule, null, "validation_error", "Schedule is paused");
    }

    /**
     * Ручной запуск, отклонённый с исключением: событие после ответа не дождётся коммита — пишется
     * независимо от запроса, а перехватчик HTTP узнаёт, что неудача уже записана.
     */
    private void recordTriggerFailure(RunScheduleEntity schedule, String action, String errorCode, String errorMessage) {
        // отметка ставится до записи: ошибка журнала не должна давать второй строки от перехватчика
        if (requestContext != null) {
            requestContext.markFailureRecorded();
        }
        if (activityRecorder == null) { return; }
        try {
            activityRecorder.recordIndependent(launchNotCreated(schedule, true, action, errorCode, errorMessage));
        } catch (RuntimeException auditFailure) {
            log.warn("schedule_manual_launch_activity_record_failed schedule_id={}", schedule.getId(), auditFailure);
        }
    }

    private static UserActivityRecord launchNotCreated(RunScheduleEntity schedule, boolean manual, String action,
            String errorCode, String errorMessage) {
        return UserActivityRecord.builder()
                .type(manual ? UserActivityType.USER_MUTATION : UserActivityType.SCHEDULER_MUTATION)
                .action(manual ? "run_schedules.trigger" : action)
                .userId(manual ? null : schedule.getCreatedBy())
                .onBehalfOf(manual ? null : "system")
                .scheduled(!manual)
                .entityType("run_schedule")
                .entityId(schedule.getId().toString())
                .entityTitle(schedule.getFlowCanonicalName())
                .projectId(schedule.getProjectId())
                .result(ActivityResult.FAILURE)
                .errorCode(errorCode)
                .errorMessage(errorMessage)
                .details(Map.of(
                        "schedule_id", schedule.getId().toString(),
                        "flow", schedule.getFlowCanonicalName(),
                        "target_branch", schedule.getTargetBranch()))
                .build();
    }

    private void markCreationFailed(RunScheduleEntity schedule, RuntimeException failure, boolean manual) {
        log.error("schedule_run_create_failed schedule_id={}", schedule.getId(), failure);
        schedule.setLastLaunchErrorCode(failure instanceof ExternalGateScheduleBindingService.BindingException binding
                ? binding.getErrorCode() : "SCHEDULE_RUN_CREATE_FAILED");
        String message = launchErrorMessage(failure);
        schedule.setLastLaunchErrorMessage(TextUtil.truncate(message, LAST_ERROR_COLUMN));
        recordLaunchNotCreated(schedule, manual, "run.launch_failed", schedule.getLastLaunchErrorCode(), message);
    }

    private List<Object> configuration(RunScheduleEntity s) {
        return java.util.Arrays.asList(s.getProjectId(), s.getFlowCanonicalName(), s.getTargetBranch(),
                s.getFeatureRequest(), s.getAiSessionMode(), s.getPublishMode(), s.getGateMode(), s.getWorkBranch(),
                parseEnvJson(s.getEnvJson()), parseOutboundHooksJson(s.getOutboundHooksJson()),
                parseStringListJson(s.getRepositoryAliasesJson()), parseStringMapJson(s.getRepositoryAliasMappingJson()),
                s.getFlowRepositoryAlias(), parseStringMapJson(s.getRepositoryBranchOverridesJson()),
                parseStringMapJson(s.getExternalGateBindingsJson()), s.isDebugMode(), s.getCronExpr(),
                s.getTimezone(), s.getOverlapStrategy());
    }

    /**
     * Полный текст ошибки запуска. В журнал он идёт без усечения: фабрика события сначала маскирует
     * его и лишь затем усекает до колонки — усечение раньше маскировки оставляло обрывок секрета.
     */
    private String launchErrorMessage(RuntimeException ex) {
        String message = TextUtil.trimToNull(ex.getMessage());
        return message == null ? ex.getClass().getSimpleName() : message;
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
            var value = objectMapper.readValue(rawEnv, MAP_TYPE);
            return value == null ? Map.of() : value;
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
            var value = objectMapper.readValue(rawJson, STRING_LIST_TYPE);
            return value == null ? List.of() : value;
        } catch (Exception ex) {
            throw new ValidationException("Failed to parse schedule repository_aliases_json");
        }
    }

    private Map<String, String> parseStringMapJson(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return Map.of();
        }
        try {
            var value = objectMapper.readValue(rawJson, STRING_MAP_TYPE);
            return value == null ? Map.of() : value;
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
