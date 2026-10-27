package ru.hgd.sdlc.externalgate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateCallbackService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateProviderRegistry;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateRedactor;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateResolutionService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateTxService;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Входящий callback: авторизация одноразовым токеном (constant-time hash),
 * коды 401/404/410, дедупликация по event id, 202 на повторы доставки.
 */
class ExternalGateCallbackServiceTest {

    private ExternalGateExecutionRepository executionRepository;
    private RunExternalGateBindingRepository bindingRepository;
    private ExternalGateTxService txService;
    private ExternalGateResolutionService resolutionService;
    private ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository runRepository;
    private ru.hgd.sdlc.application.externalgate.port.out.ExternalGateCallbackRepository callbackRepository;
    private ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository adapterConfigRepository;
    private ExternalGateProviderPort provider;
    private ExternalGateCallbackService service;
    private ExternalGateProperties properties;

    private final UUID executionId = UUID.randomUUID();
    private final UUID bindingId = UUID.randomUUID();
    private static final String TOKEN = "one-time-callback-token";

    @BeforeEach
    void setUp() {
        executionRepository = mock(ExternalGateExecutionRepository.class);
        bindingRepository = mock(RunExternalGateBindingRepository.class);
        txService = mock(ExternalGateTxService.class);
        resolutionService = mock(ExternalGateResolutionService.class);
        provider = mock(ExternalGateProviderPort.class);
        when(provider.type()).thenReturn("jenkins");
        properties = new ExternalGateProperties();
        runRepository = mock(ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository.class);
        when(runRepository.findById(runId)).thenReturn(Optional.of(ru.hgd.sdlc.domain.execution.RunEntity.builder()
                .id(runId).projectId(runProjectId).build()));
        callbackRepository = mock(ru.hgd.sdlc.application.externalgate.port.out.ExternalGateCallbackRepository.class);
        adapterConfigRepository = mock(ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository.class);
        // по умолчанию адаптер без привязанного ключа — прежняя семантика
        when(adapterConfigRepository.findById(any())).thenReturn(Optional.empty());
        when(callbackRepository.findByExecutionIdAndDedupeKey(any(), any())).thenReturn(Optional.empty());
        service = new ExternalGateCallbackService(
                executionRepository,
                bindingRepository,
                new ExternalGateProviderRegistry(List.of(provider)),
                txService,
                resolutionService,
                properties,
                runRepository,
                callbackRepository,
                new com.fasterxml.jackson.databind.ObjectMapper(),
                adapterConfigRepository);

        when(bindingRepository.findById(bindingId)).thenReturn(Optional.of(
                ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity.builder()
                        .id(bindingId).runId(UUID.randomUUID()).nodeId("g").adapterId("jenkins@t")
                        .configYaml("connection: {}").configSha256("x")
                        .bindingSource("AUTO_SINGLE").boundAt(Instant.now()).build()));
    }

    // фиксированы на тест: стаб runRepository в setUp, чтобы не вкладывать
    // when() в when() (Mockito UnfinishedStubbing)
    private final UUID runId = UUID.randomUUID();
    private final UUID runProjectId = UUID.randomUUID();

    private ExternalGateExecutionEntity execution(ExternalGateExecutionStatus status, Instant expiresAt) {
        return ExternalGateExecutionEntity.builder()
                .id(executionId).runId(runId)
                .nodeExecutionId(UUID.randomUUID()).nodeId("g")
                .bindingId(bindingId).adapterId("jenkins@t").providerType("jenkins")
                .completionMode(ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode.CALLBACK)
                .status(status)
                .deadlineAt(Instant.now().plusSeconds(600))
                .startedAt(Instant.now())
                .build();
    }

    /** Валидный ApiKey-контекст: ключ привязан к проекту рана тестового execution. */
    private ExternalGateCallbackService.ApiKeyAuth apiKeyAuth() {
        return new ExternalGateCallbackService.ApiKeyAuth(UUID.randomUUID(), java.util.Set.of(runProjectId.toString()));
    }

    private String body(String result) {
        return "{\"gate_id\": \"" + executionId + "\", \"building\": false, \"result\": \"" + result + "\"}";
    }

    @Test
    void validApiKeyResolvesTerminalCallback() {
        ExternalGateExecutionEntity execution = execution(ExternalGateExecutionStatus.WAITING,
                Instant.now().plusSeconds(60));
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        when(txService.appendExchange(any())).thenAnswer(invocation -> {
            ExternalGateTxService.AppendExchangeRequest request = invocation.getArgument(0);
            return ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeEntity.builder()
                    .id(UUID.randomUUID())
                    .executionId(request.executionId())
                    .sequenceNo(1)
                    .duplicateCount(0)
                    .requestMethod("POST")
                    .requestUrl("u")
                    .createdAt(Instant.now())
                    .build();
        });
        when(provider.parseCallback(any(), any(), any())).thenReturn(
                new ExternalGateProviderPort.CallbackTerminal(
                        new ExternalGateProviderPort.TerminalResult(
                                ExternalGateProviderPort.GateOutcome.SUCCESS, "SUCCESS", 9, null)));

        ExternalGateCallbackService.Accepted accepted =
                service.accept("jenkins", "ApiKey hgd_test", "evt-1", body("SUCCESS"), apiKeyAuth());

        assertThat(accepted.result()).isEqualTo(ExternalGateCallbackService.AcceptResult.ACCEPTED);
        verify(resolutionService).resolveTerminal(eq(executionId), any(), eq("CALLBACK"), any());
    }

    @Test
    void missingApiKeyIsRejectedWith401() {
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(
                execution(ExternalGateExecutionStatus.WAITING, Instant.now().plusSeconds(60))));
        assertThatThrownBy(() -> service.accept("jenkins", "ApiKey hgd_test", "evt", body("SUCCESS"), null))
                .isInstanceOf(ExternalGateCallbackService.CallbackRejectedException.class)
                .satisfies(ex -> assertThat(((ExternalGateCallbackService.CallbackRejectedException) ex).status())
                        .isEqualTo(401));
        verify(resolutionService, never()).resolveTerminal(any(), any(), any(), any());
    }

    @Test
    void unknownGateIs404() {
        when(executionRepository.findById(executionId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.accept("jenkins", "ApiKey hgd_test", "e", body("SUCCESS"), apiKeyAuth()))
                .isInstanceOf(ExternalGateCallbackService.CallbackRejectedException.class)
                .satisfies(ex -> assertThat(((ExternalGateCallbackService.CallbackRejectedException) ex).status())
                        .isEqualTo(404));

        // гейт с прошедшим deadline: результат не может обогнать on_timeout — 410
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(
                ExternalGateExecutionEntity.builder()
                        .id(executionId).runId(runId)
                        .nodeExecutionId(UUID.randomUUID()).nodeId("g")
                        .bindingId(bindingId).adapterId("jenkins@t").providerType("jenkins")
                        .completionMode(ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode.CALLBACK)
                        .status(ExternalGateExecutionStatus.WAITING)
                        .deadlineAt(Instant.now().minusSeconds(1))
                        .startedAt(Instant.now())
                        .build()));
        assertThatThrownBy(() -> service.accept("jenkins", "ApiKey hgd_test", "e", body("SUCCESS"), apiKeyAuth()))
                .isInstanceOf(ExternalGateCallbackService.CallbackRejectedException.class)
                .satisfies(ex -> assertThat(((ExternalGateCallbackService.CallbackRejectedException) ex).status())
                        .isEqualTo(410));
    }

    @Test
    void terminalGateIsGone() {
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(
                execution(ExternalGateExecutionStatus.RESOLVED, Instant.now().plusSeconds(60))));
        assertThatThrownBy(() -> service.accept("jenkins", "ApiKey hgd_test", "e", body("SUCCESS"), apiKeyAuth()))
                .isInstanceOf(ExternalGateCallbackService.CallbackRejectedException.class)
                .satisfies(ex -> assertThat(((ExternalGateCallbackService.CallbackRejectedException) ex).status())
                        .isEqualTo(410));
    }

    @Test
    void duplicateEventIncrementsDuplicateCountWithoutSecondResolution() {
        // DELIVERY_UNKNOWN — не разрешим повторно (авто-retry запрещён) и не
        // терминален: дубль честно отдаётся как DUPLICATE без второго разрешения.
        // Для WAITING дубль обязан дожать разрешение (тест ниже), терминальные
        // гейты отсекаются раньше (410).
        ExternalGateExecutionEntity execution = execution(ExternalGateExecutionStatus.DELIVERY_UNKNOWN,
                Instant.now().plusSeconds(60));
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        when(provider.parseCallback(any(), any(), any())).thenReturn(
                new ExternalGateProviderPort.CallbackTerminal(
                        new ExternalGateProviderPort.TerminalResult(
                                ExternalGateProviderPort.GateOutcome.REWORK, "FAILURE", 9, null)));
        when(txService.appendExchange(any())).thenAnswer(invocation -> {
            ExternalGateTxService.AppendExchangeRequest request = invocation.getArgument(0);
            return ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeEntity.builder()
                    .id(UUID.randomUUID())
                    .executionId(request.executionId())
                    .sequenceNo(1)
                    .duplicateCount(2)
                    .requestMethod("POST")
                    .requestUrl("u")
                    .createdAt(Instant.now())
                    .build();
        });

        ExternalGateCallbackService.Accepted accepted =
                service.accept("jenkins", "ApiKey hgd_test", "evt-dup", body("FAILURE"), apiKeyAuth());

        assertThat(accepted.result()).isEqualTo(ExternalGateCallbackService.AcceptResult.DUPLICATE);
        verify(resolutionService, never()).resolveTerminal(any(), any(), any(), any());
    }

    @Test
    void callbackAfterDeadlineIs410AndJournalledAsLate() {
        // P1/P2: результат после deadline не может обогнать on_timeout; первое
        // позднее событие остаётся в журнале с пометкой LATE
        ExternalGateExecutionEntity expired = ExternalGateExecutionEntity.builder()
                .id(executionId).runId(runId)
                .nodeExecutionId(UUID.randomUUID()).nodeId("g")
                .bindingId(bindingId).adapterId("jenkins@t").providerType("jenkins")
                .completionMode(ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode.CALLBACK)
                .status(ExternalGateExecutionStatus.WAITING)
                .deadlineAt(Instant.now().minusSeconds(1))
                .startedAt(Instant.now())
                .build();
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(expired));

        assertThatThrownBy(() -> service.accept("jenkins", "ApiKey hgd_test", "evt-late", body("SUCCESS"), apiKeyAuth()))
                .isInstanceOf(ExternalGateCallbackService.CallbackRejectedException.class)
                .satisfies(ex -> assertThat(((ExternalGateCallbackService.CallbackRejectedException) ex).status())
                        .isEqualTo(410));
        verify(txService).appendExchange(org.mockito.ArgumentMatchers.argThat(request ->
                request != null && "LATE: deadline passed".equals(request.observation())));
        verify(resolutionService, never()).resolveTerminal(any(), any(), any(), any());
    }

    @Test
    void terminalGateLateCallbackIsJournalledBefore410() {
        // P2: поздний callback на терминальный гейт фиксируется, а не молча гасится
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(
                execution(ExternalGateExecutionStatus.RESOLVED, Instant.now().plusSeconds(60))));

        assertThatThrownBy(() -> service.accept("jenkins", "ApiKey hgd_test", "evt-late-2", body("SUCCESS"), apiKeyAuth()))
                .isInstanceOf(ExternalGateCallbackService.CallbackRejectedException.class)
                .satisfies(ex -> assertThat(((ExternalGateCallbackService.CallbackRejectedException) ex).status())
                        .isEqualTo(410));
        verify(txService).appendExchange(org.mockito.ArgumentMatchers.argThat(request ->
                request != null && request.observation() != null && request.observation().startsWith("LATE")));
    }

    @Test
    void duplicateEventRetriesResolutionWhenGateStillUnresolved() {
        // P1: первая доставка могла зафиксировать exchange и не доехать до
        // разрешения — дубль обязан дожать разрешение, а не отдать DUPLICATE
        ExternalGateExecutionEntity execution = execution(ExternalGateExecutionStatus.WAITING,
                Instant.now().plusSeconds(60));
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        when(txService.appendExchange(any())).thenAnswer(invocation -> {
            ExternalGateTxService.AppendExchangeRequest request = invocation.getArgument(0);
            return ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeEntity.builder()
                    .id(UUID.randomUUID())
                    .executionId(request.executionId())
                    .sequenceNo(1)
                    .duplicateCount(1)
                    .requestMethod("POST")
                    .requestUrl("u")
                    .createdAt(Instant.now())
                    .build();
        });
        when(provider.parseCallback(any(), any(), any())).thenReturn(
                new ExternalGateProviderPort.CallbackTerminal(
                        new ExternalGateProviderPort.TerminalResult(
                                ExternalGateProviderPort.GateOutcome.SUCCESS, "SUCCESS", 9, null)));

        ExternalGateCallbackService.Accepted accepted =
                service.accept("jenkins", "ApiKey hgd_test", "evt-dup", body("SUCCESS"), apiKeyAuth());

        assertThat(accepted.result()).isEqualTo(ExternalGateCallbackService.AcceptResult.ACCEPTED);
        verify(resolutionService).resolveTerminal(eq(executionId), any(), eq("CALLBACK"), any());
    }

    @Test
    void buildingTrueProgressEventIsAcceptedButNotTerminal() {
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(
                execution(ExternalGateExecutionStatus.WAITING, Instant.now().plusSeconds(60))));
        when(txService.appendExchange(any())).thenAnswer(invocation -> {
            ExternalGateTxService.AppendExchangeRequest request = invocation.getArgument(0);
            return ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeEntity.builder()
                    .id(UUID.randomUUID())
                    .executionId(request.executionId())
                    .sequenceNo(1)
                    .duplicateCount(0)
                    .requestMethod("POST")
                    .requestUrl("u")
                    .createdAt(Instant.now())
                    .build();
        });
        when(provider.parseCallback(any(), any(), any()))
                .thenReturn(new ExternalGateProviderPort.CallbackIgnored("building=true"));

        ExternalGateCallbackService.Accepted accepted = service.accept("jenkins", "ApiKey hgd_test", "e",
                "{\"gate_id\": \"" + executionId + "\", \"building\": true}", apiKeyAuth());

        assertThat(accepted.result()).isEqualTo(ExternalGateCallbackService.AcceptResult.NON_TERMINAL);
        verify(resolutionService, never()).resolveTerminal(any(), any(), any(), any());
    }

    @Test
    void longEventIdIsTruncatedToFitDedupeColumn() {
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(
                execution(ExternalGateExecutionStatus.WAITING, Instant.now().plusSeconds(60))));
        when(provider.parseCallback(any(), any(), any())).thenReturn(
                new ExternalGateProviderPort.CallbackTerminal(
                        new ExternalGateProviderPort.TerminalResult(
                                ExternalGateProviderPort.GateOutcome.SUCCESS, "SUCCESS", 1, null)));
        when(txService.appendExchange(any())).thenAnswer(invocation -> {
            ExternalGateTxService.AppendExchangeRequest request = invocation.getArgument(0);
            return ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeEntity.builder()
                    .id(UUID.randomUUID())
                    .executionId(request.executionId())
                    .sequenceNo(1)
                    .duplicateCount(0)
                    .requestMethod("POST")
                    .requestUrl("u")
                    .createdAt(Instant.now())
                    .build();
        });
        String longEventId = "evt-".repeat(60);

        service.accept("jenkins", "ApiKey hgd_test", longEventId, body("SUCCESS"), apiKeyAuth());

        org.mockito.ArgumentCaptor<ExternalGateTxService.AppendExchangeRequest> captor =
                org.mockito.ArgumentCaptor.forClass(ExternalGateTxService.AppendExchangeRequest.class);
        verify(txService).appendExchange(captor.capture());
        assertThat(captor.getValue().dedupeKey()).hasSizeLessThanOrEqualTo(200);
    }

    @Test
    void apiKeySchemeAcceptsCallbackWhenKeyBoundToRunProject() throws Exception {
        // ApiKey-схема: платформенный ключ, выданный внешней системе один раз.
        // Колбек принимается без одноразового токена гейта, если ключ
        // привязан к проекту рана (та же модель доступа, что у /external/v1/runs/launch)
        UUID projectId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ExternalGateExecutionEntity execution = execution(ExternalGateExecutionStatus.WAITING,
                Instant.now().plusSeconds(60));
        ExternalGateExecutionEntity bound = ExternalGateExecutionEntity.builder()
                .id(executionId).runId(runId)
                .nodeExecutionId(UUID.randomUUID()).nodeId("g")
                .bindingId(bindingId).adapterId("jenkins@t").providerType("jenkins")
                .completionMode(ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode.CALLBACK)
                .status(ExternalGateExecutionStatus.WAITING)
                .deadlineAt(Instant.now().plusSeconds(600))
                .startedAt(Instant.now())
                .build();
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(bound));
        ru.hgd.sdlc.domain.execution.RunEntity run = ru.hgd.sdlc.domain.execution.RunEntity.builder()
                .id(runId).projectId(projectId).build();
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        when(txService.appendExchange(any())).thenAnswer(invocation -> {
            ExternalGateTxService.AppendExchangeRequest request = invocation.getArgument(0);
            return ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeEntity.builder()
                    .id(UUID.randomUUID())
                    .executionId(request.executionId())
                    .sequenceNo(1)
                    .duplicateCount(0)
                    .requestMethod("POST")
                    .requestUrl("u")
                    .createdAt(Instant.now())
                    .build();
        });
        when(provider.parseCallback(any(), any(), any())).thenReturn(
                new ExternalGateProviderPort.CallbackTerminal(
                        new ExternalGateProviderPort.TerminalResult(
                                ExternalGateProviderPort.GateOutcome.SUCCESS, "SUCCESS", 9, null)));
        var principal = new ru.hgd.sdlc.adapters.rest.auth.ApiKeyAuthFilter.ApiKeyPrincipal(
                new ru.hgd.sdlc.domain.auth.ApiKeyEntity(UUID.randomUUID(), "ci", "p", "h",
                        Instant.now().plusSeconds(600), Instant.now(), "admin",
                        java.util.Set.of(projectId.toString())));

        ExternalGateCallbackService.Accepted accepted = service.accept("jenkins",
                "ApiKey hgd_ignored_by_service", "evt-apikey", body("SUCCESS"),
                new ExternalGateCallbackService.ApiKeyAuth(principal.apiKey().getId(), principal.apiKey().getAllowedProjectIds()));

        assertThat(accepted.result()).isEqualTo(ExternalGateCallbackService.AcceptResult.ACCEPTED);
        verify(resolutionService).resolveTerminal(eq(executionId), any(), eq("CALLBACK"), any());
    }

    @Test
    void apiKeySchemeRejectsCallbackWhenKeyNotBoundToRunProject() throws Exception {
        UUID runId = UUID.randomUUID();
        ExternalGateExecutionEntity execution = execution(ExternalGateExecutionStatus.WAITING,
                Instant.now().plusSeconds(60));
        ExternalGateExecutionEntity bound = ExternalGateExecutionEntity.builder()
                .id(executionId).runId(runId)
                .nodeExecutionId(UUID.randomUUID()).nodeId("g")
                .bindingId(bindingId).adapterId("jenkins@t").providerType("jenkins")
                .completionMode(ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode.CALLBACK)
                .status(ExternalGateExecutionStatus.WAITING)
                .deadlineAt(Instant.now().plusSeconds(600))
                .startedAt(Instant.now())
                .build();
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(bound));
        ru.hgd.sdlc.domain.execution.RunEntity run = ru.hgd.sdlc.domain.execution.RunEntity.builder()
                .id(runId).projectId(UUID.randomUUID()).build();
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        var principal = new ru.hgd.sdlc.adapters.rest.auth.ApiKeyAuthFilter.ApiKeyPrincipal(
                new ru.hgd.sdlc.domain.auth.ApiKeyEntity(UUID.randomUUID(), "ci", "p", "h",
                        Instant.now().plusSeconds(600), Instant.now(), "admin",
                        java.util.Set.of(UUID.randomUUID().toString())));

        assertThatThrownBy(() -> service.accept("jenkins", "ApiKey hgd_x", "evt", body("SUCCESS"),
                        new ExternalGateCallbackService.ApiKeyAuth(principal.apiKey().getId(), principal.apiKey().getAllowedProjectIds())))
                .isInstanceOf(ExternalGateCallbackService.CallbackRejectedException.class)
                .satisfies(ex -> assertThat(((ExternalGateCallbackService.CallbackRejectedException) ex).status())
                        .isEqualTo(403));
        verify(resolutionService, never()).resolveTerminal(any(), any(), any(), any());
    }

    @Test
    void apiKeySchemeWithUnauthenticatedPrincipalIs401() throws Exception {
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(
                execution(ExternalGateExecutionStatus.WAITING, Instant.now().plusSeconds(60))));

        // фильтр не аутентифицировал ключ (заголовок есть, principal нет)
        assertThatThrownBy(() -> service.accept("jenkins", "ApiKey hgd_bad", "evt", body("SUCCESS"), null))
                .isInstanceOf(ExternalGateCallbackService.CallbackRejectedException.class)
                .satisfies(ex -> assertThat(((ExternalGateCallbackService.CallbackRejectedException) ex).status())
                        .isEqualTo(401));
    }

    @Test
    void bearerSchemeStillWorksThroughNewSignature() throws Exception {
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(
                execution(ExternalGateExecutionStatus.WAITING, Instant.now().plusSeconds(60))));
        assertThatThrownBy(() -> service.accept("jenkins", "Bearer wrong", "evt", body("SUCCESS"), null))
                .isInstanceOf(ExternalGateCallbackService.CallbackRejectedException.class)
                .satisfies(ex -> assertThat(((ExternalGateCallbackService.CallbackRejectedException) ex).status())
                        .isEqualTo(401));
    }

    @Test
    void adapterBoundApiKeyRejectsMissingAndWrongKey() {
        ExternalGateExecutionEntity execution = execution(ExternalGateExecutionStatus.WAITING,
                Instant.now().plusSeconds(60));
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        UUID boundKey = UUID.randomUUID();
        when(adapterConfigRepository.findById("jenkins@t")).thenReturn(Optional.of(
                ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity.builder()
                        .id("jenkins@t").callbackApiKeyId(boundKey).build()));

        // без ApiKey-схемы колбек не принимается
        assertThatThrownBy(() -> service.acceptGeneric(execution.getRunId(), executionId,
                null, null, "success", null, null, "{}"))
                .isInstanceOf(ExternalGateCallbackService.CallbackRejectedException.class)
                .satisfies(ex -> assertThat(((ExternalGateCallbackService.CallbackRejectedException) ex).status())
                        .isEqualTo(401));

        // чужой (но валидный) ключ отклоняется
        assertThatThrownBy(() -> service.acceptGeneric(execution.getRunId(), executionId,
                "ApiKey hgd_other", null, "success", null,
                new ExternalGateCallbackService.ApiKeyAuth(UUID.randomUUID(), java.util.Set.of()), "{}"))
                .isInstanceOf(ExternalGateCallbackService.CallbackRejectedException.class)
                .satisfies(ex -> assertThat(((ExternalGateCallbackService.CallbackRejectedException) ex).status())
                        .isEqualTo(403));
    }

    @Test
    void adapterBoundApiKeyAcceptsMatchingKey() {
        ExternalGateExecutionEntity execution = execution(ExternalGateExecutionStatus.WAITING,
                Instant.now().plusSeconds(60));
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        UUID boundKey = UUID.randomUUID();
        when(adapterConfigRepository.findById("jenkins@t")).thenReturn(Optional.of(
                ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity.builder()
                        .id("jenkins@t").callbackApiKeyId(boundKey).build()));
        when(runRepository.findById(execution.getRunId())).thenReturn(Optional.of(
                ru.hgd.sdlc.domain.execution.RunEntity.builder()
                        .id(execution.getRunId()).projectId(UUID.randomUUID()).build()));
        when(txService.appendExchange(any())).thenAnswer(invocation -> {
            ExternalGateTxService.AppendExchangeRequest request = invocation.getArgument(0);
            return ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeEntity.builder()
                    .id(UUID.randomUUID())
                    .executionId(request.executionId())
                    .sequenceNo(1)
                    .duplicateCount(0)
                    .requestMethod("POST")
                    .requestUrl("u")
                    .createdAt(Instant.now())
                    .build();
        });

        String runProjectId = runRepository.findById(execution.getRunId()).orElseThrow().getProjectId().toString();
        ExternalGateCallbackService.Accepted accepted = service.acceptGeneric(
                execution.getRunId(), executionId, "ApiKey hgd_bound", null, "success", null,
                new ExternalGateCallbackService.ApiKeyAuth(boundKey, java.util.Set.of(runProjectId)), "{}");

        assertThat(accepted.result()).isEqualTo(ExternalGateCallbackService.AcceptResult.ACCEPTED);
        verify(resolutionService).resolveTerminal(any(), any(), eq("CALLBACK"), any());
    }

    // ───────── generic-колбек POST /api/external-gates/callback/{runId}/{gateId} ─────────

    @Test
    void genericCallbackSuccessResolvesTerminalAndRecordsRow() {
        ExternalGateExecutionEntity execution = execution(ExternalGateExecutionStatus.WAITING,
                Instant.now().plusSeconds(60));
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        when(txService.appendExchange(any())).thenAnswer(invocation -> {
            ExternalGateTxService.AppendExchangeRequest request = invocation.getArgument(0);
            return ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeEntity.builder()
                    .id(UUID.randomUUID())
                    .executionId(request.executionId())
                    .sequenceNo(1)
                    .duplicateCount(0)
                    .requestMethod("POST")
                    .requestUrl("u")
                    .createdAt(Instant.now())
                    .build();
        });

        ExternalGateCallbackService.Accepted accepted = service.acceptGeneric(
                execution.getRunId(), executionId, "ApiKey hgd_test", null,
                "success", java.util.Map.of("tests", 5, "failed", 0), apiKeyAuth(),
                "{\"status\": \"success\", \"details\": {\"tests\": 5}}");

        assertThat(accepted.result()).isEqualTo(ExternalGateCallbackService.AcceptResult.ACCEPTED);
        verify(resolutionService).resolveTerminal(eq(executionId), org.mockito.ArgumentMatchers.argThat(
                        terminal -> terminal != null
                                && terminal.outcome() == ExternalGateProviderPort.GateOutcome.SUCCESS),
                eq("CALLBACK"), any());
        // строка колбека: runId/gateId/status + details как JSON
        verify(callbackRepository).save(org.mockito.ArgumentMatchers.argThat(row ->
                row != null
                        && row.getExecutionId().equals(executionId)
                        && row.getRunId().equals(execution.getRunId())
                        && "success".equals(row.getStatus())
                        && row.getDetailsJson() != null && row.getDetailsJson().contains("\"tests\":5")));
    }

    @Test
    void genericCallbackFailureMapsToRework() {
        ExternalGateExecutionEntity execution = execution(ExternalGateExecutionStatus.WAITING,
                Instant.now().plusSeconds(60));
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        when(txService.appendExchange(any())).thenAnswer(invocation -> {
            ExternalGateTxService.AppendExchangeRequest request = invocation.getArgument(0);
            return ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeEntity.builder()
                    .id(UUID.randomUUID())
                    .executionId(request.executionId())
                    .sequenceNo(1)
                    .duplicateCount(0)
                    .requestMethod("POST")
                    .requestUrl("u")
                    .createdAt(Instant.now())
                    .build();
        });

        service.acceptGeneric(execution.getRunId(), executionId, "ApiKey hgd_test", null,
                "failed", null, apiKeyAuth(), "{\"status\": \"failed\"}");

        verify(resolutionService).resolveTerminal(eq(executionId), org.mockito.ArgumentMatchers.argThat(
                        terminal -> terminal != null
                                && terminal.outcome() == ExternalGateProviderPort.GateOutcome.REWORK),
                eq("CALLBACK"), any());
    }

    @Test
    void genericCallbackUnknownStatusIsRecordedButNonTerminal() {
        ExternalGateExecutionEntity execution = execution(ExternalGateExecutionStatus.WAITING,
                Instant.now().plusSeconds(60));
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        when(txService.appendExchange(any())).thenAnswer(invocation -> {
            ExternalGateTxService.AppendExchangeRequest request = invocation.getArgument(0);
            return ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeEntity.builder()
                    .id(UUID.randomUUID())
                    .executionId(request.executionId())
                    .sequenceNo(1)
                    .duplicateCount(0)
                    .requestMethod("POST")
                    .requestUrl("u")
                    .createdAt(Instant.now())
                    .build();
        });

        ExternalGateCallbackService.Accepted accepted = service.acceptGeneric(
                execution.getRunId(), executionId, "ApiKey hgd_test", null,
                "running", java.util.Map.of("progress", 42), apiKeyAuth(), "{\"status\": \"running\"}");

        assertThat(accepted.result()).isEqualTo(ExternalGateCallbackService.AcceptResult.NON_TERMINAL);
        verify(resolutionService, never()).resolveTerminal(any(), any(), any(), any());
        verify(callbackRepository).save(org.mockito.ArgumentMatchers.argThat(row ->
                row != null && "running".equals(row.getStatus())));
    }

    @Test
    void genericCallbackRejectsRunMismatchAndMissingStatus() {
        ExternalGateExecutionEntity execution = execution(ExternalGateExecutionStatus.WAITING,
                Instant.now().plusSeconds(60));
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(execution));

        // чужой runId в пути — колбек не этого рана
        assertThatThrownBy(() -> service.acceptGeneric(UUID.randomUUID(), executionId,
                null, null, "success", null, null, "{}"))
                .isInstanceOf(ExternalGateCallbackService.CallbackRejectedException.class)
                .satisfies(ex -> assertThat(((ExternalGateCallbackService.CallbackRejectedException) ex).status())
                        .isEqualTo(404));
        // status обязателен: без него внешний вызов невалиден
        assertThatThrownBy(() -> service.acceptGeneric(execution.getRunId(), executionId,
                "Bearer " + TOKEN, null, "  ", null, null, "{}"))
                .isInstanceOf(ExternalGateCallbackService.CallbackRejectedException.class)
                .satisfies(ex -> assertThat(((ExternalGateCallbackService.CallbackRejectedException) ex).status())
                        .isEqualTo(400));
    }

    @Test
    void genericCallbackDuplicateDeliveryReResolvesWhileWaiting() {
        ExternalGateExecutionEntity execution = execution(ExternalGateExecutionStatus.WAITING,
                Instant.now().plusSeconds(60));
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(execution));
        // exchange уже видел этот dedupe-ключ (повтор доставки)
        when(txService.appendExchange(any())).thenAnswer(invocation -> {
            ExternalGateTxService.AppendExchangeRequest request = invocation.getArgument(0);
            return ru.hgd.sdlc.domain.externalgate.ExternalGateExchangeEntity.builder()
                    .id(UUID.randomUUID())
                    .executionId(request.executionId())
                    .sequenceNo(2)
                    .duplicateCount(1)
                    .requestMethod("POST")
                    .requestUrl("u")
                    .createdAt(Instant.now())
                    .build();
        });

        ExternalGateCallbackService.Accepted accepted = service.acceptGeneric(
                execution.getRunId(), executionId, "ApiKey hgd_test", "evt-9",
                "success", null, apiKeyAuth(), "{\"status\": \"success\"}");

        // дубль при ещё ждущем гейте повторяет разрешение (первая доставка могла
        // не доехать) — идемпотентность гарантирует claim-CAS в resolveTerminal
        assertThat(accepted.result()).isEqualTo(ExternalGateCallbackService.AcceptResult.ACCEPTED);
        verify(resolutionService).resolveTerminal(eq(executionId), any(), eq("CALLBACK"), any());
    }
}
