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
        properties.setInboundEnabled(true);
        service = new ExternalGateCallbackService(
                executionRepository,
                bindingRepository,
                new ExternalGateProviderRegistry(List.of(provider)),
                txService,
                resolutionService,
                properties);

        when(bindingRepository.findById(bindingId)).thenReturn(Optional.of(
                ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity.builder()
                        .id(bindingId).runId(UUID.randomUUID()).nodeId("g").adapterId("jenkins@t")
                        .configYaml("connection: {}").configSha256("x")
                        .bindingSource("AUTO_SINGLE").boundAt(Instant.now()).build()));
    }

    private ExternalGateExecutionEntity execution(ExternalGateExecutionStatus status, Instant expiresAt) {
        return ExternalGateExecutionEntity.builder()
                .id(executionId).runId(UUID.randomUUID())
                .nodeExecutionId(UUID.randomUUID()).nodeId("g")
                .bindingId(bindingId).adapterId("jenkins@t").providerType("jenkins")
                .completionMode(ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode.CALLBACK)
                .status(status)
                .deadlineAt(Instant.now().plusSeconds(600))
                .callbackTokenHash(ExternalGateRedactor.sha256Hex(TOKEN))
                .callbackTokenExpiresAt(expiresAt)
                .startedAt(Instant.now())
                .build();
    }

    private String body(String result) {
        return "{\"gate_id\": \"" + executionId + "\", \"building\": false, \"result\": \"" + result + "\"}";
    }

    @Test
    void validTokenResolvesTerminalCallback() {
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
                service.accept("jenkins", "Bearer " + TOKEN, "evt-1", body("SUCCESS"));

        assertThat(accepted.result()).isEqualTo(ExternalGateCallbackService.AcceptResult.ACCEPTED);
        verify(resolutionService).resolveTerminal(eq(executionId), any(), eq("CALLBACK"), any());
    }

    @Test
    void invalidTokenIsRejectedWith401() {
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(
                execution(ExternalGateExecutionStatus.WAITING, Instant.now().plusSeconds(60))));
        assertThatThrownBy(() -> service.accept("jenkins", "Bearer wrong-token", "evt", body("SUCCESS")))
                .isInstanceOf(ExternalGateCallbackService.CallbackRejectedException.class)
                .satisfies(ex -> assertThat(((ExternalGateCallbackService.CallbackRejectedException) ex).status())
                        .isEqualTo(401));
        verify(resolutionService, never()).resolveTerminal(any(), any(), any(), any());
    }

    @Test
    void unknownGateIs404AndExpiredTokenIs410() {
        when(executionRepository.findById(executionId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.accept("jenkins", "Bearer " + TOKEN, "e", body("SUCCESS")))
                .isInstanceOf(ExternalGateCallbackService.CallbackRejectedException.class)
                .satisfies(ex -> assertThat(((ExternalGateCallbackService.CallbackRejectedException) ex).status())
                        .isEqualTo(404));

        when(executionRepository.findById(executionId)).thenReturn(Optional.of(
                execution(ExternalGateExecutionStatus.WAITING, Instant.now().minusSeconds(1))));
        assertThatThrownBy(() -> service.accept("jenkins", "Bearer " + TOKEN, "e", body("SUCCESS")))
                .isInstanceOf(ExternalGateCallbackService.CallbackRejectedException.class)
                .satisfies(ex -> assertThat(((ExternalGateCallbackService.CallbackRejectedException) ex).status())
                        .isEqualTo(410));
    }

    @Test
    void terminalGateIsGone() {
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(
                execution(ExternalGateExecutionStatus.RESOLVED, Instant.now().plusSeconds(60))));
        assertThatThrownBy(() -> service.accept("jenkins", "Bearer " + TOKEN, "e", body("SUCCESS")))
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
                service.accept("jenkins", "Bearer " + TOKEN, "evt-dup", body("FAILURE"));

        assertThat(accepted.result()).isEqualTo(ExternalGateCallbackService.AcceptResult.DUPLICATE);
        verify(resolutionService, never()).resolveTerminal(any(), any(), any(), any());
    }

    @Test
    void callbackAfterDeadlineIs410AndJournalledAsLate() {
        // P1/P2: результат после deadline не может обогнать on_timeout; первое
        // позднее событие остаётся в журнале с пометкой LATE
        ExternalGateExecutionEntity expired = ExternalGateExecutionEntity.builder()
                .id(executionId).runId(UUID.randomUUID())
                .nodeExecutionId(UUID.randomUUID()).nodeId("g")
                .bindingId(bindingId).adapterId("jenkins@t").providerType("jenkins")
                .completionMode(ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode.CALLBACK)
                .status(ExternalGateExecutionStatus.WAITING)
                .deadlineAt(Instant.now().minusSeconds(1))
                .callbackTokenHash(ExternalGateRedactor.sha256Hex(TOKEN))
                .callbackTokenExpiresAt(Instant.now().plusSeconds(300))
                .startedAt(Instant.now())
                .build();
        when(executionRepository.findById(executionId)).thenReturn(Optional.of(expired));

        assertThatThrownBy(() -> service.accept("jenkins", "Bearer " + TOKEN, "evt-late", body("SUCCESS")))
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

        assertThatThrownBy(() -> service.accept("jenkins", "Bearer " + TOKEN, "evt-late-2", body("SUCCESS")))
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
                service.accept("jenkins", "Bearer " + TOKEN, "evt-dup", body("SUCCESS"));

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

        ExternalGateCallbackService.Accepted accepted = service.accept("jenkins", "Bearer " + TOKEN, "e",
                "{\"gate_id\": \"" + executionId + "\", \"building\": true}");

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

        service.accept("jenkins", "Bearer " + TOKEN, longEventId, body("SUCCESS"));

        org.mockito.ArgumentCaptor<ExternalGateTxService.AppendExchangeRequest> captor =
                org.mockito.ArgumentCaptor.forClass(ExternalGateTxService.AppendExchangeRequest.class);
        verify(txService).appendExchange(captor.capture());
        assertThat(captor.getValue().dedupeKey()).hasSizeLessThanOrEqualTo(200);
    }

    @Test
    void disabledInboundReceives404() {
        properties.setInboundEnabled(false);
        assertThatThrownBy(() -> service.accept("jenkins", "Bearer " + TOKEN, "e", body("SUCCESS")))
                .isInstanceOf(ExternalGateCallbackService.CallbackRejectedException.class)
                .satisfies(ex -> assertThat(((ExternalGateCallbackService.CallbackRejectedException) ex).status())
                        .isEqualTo(404));
    }
}
