package ru.hgd.sdlc.externalgate;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.out.*;
import ru.hgd.sdlc.application.externalgate.service.*;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.externalgate.*;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class ExternalGateCallbackServiceTest {
    private final UUID projectId = UUID.randomUUID();
    private final UUID runId = UUID.randomUUID();
    private final UUID gateId = UUID.randomUUID();
    private final UUID bindingId = UUID.randomUUID();
    private final String token = new ExternalGateCallbackTokenService().issue().plaintext();
    private ExternalGateExecutionRepository executions;
    private ExternalAdapterConfigRepository adapters;
    private ExternalGateTxService tx;
    private ExternalGateResolutionService resolutions;
    private ExternalGateCallbackService service;
    private ExternalGateProviderPort provider;
    private ExternalGateExecutionEntity execution;
    private ExternalGateExchangeRepository exchanges;
    private ExternalGateCallbackRepository callbacks;

    @BeforeEach
    void setUp() {
        executions = mock(ExternalGateExecutionRepository.class);
        adapters = mock(ExternalAdapterConfigRepository.class);
        tx = mock(ExternalGateTxService.class);
        resolutions = mock(ExternalGateResolutionService.class);
        provider = mock(ExternalGateProviderPort.class);
        when(provider.type()).thenReturn("jenkins");
        ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
        when(runs.findById(runId)).thenReturn(Optional.of(RunEntity.builder().id(runId).projectId(projectId).build()));
        RunExternalGateBindingRepository bindings = mock(RunExternalGateBindingRepository.class);
        when(bindings.findById(bindingId)).thenReturn(Optional.of(RunExternalGateBindingEntity.builder()
                .id(bindingId).runId(runId).nodeId("gate").adapterId("jenkins@a")
                .configYaml("connection: {}").configSha256("x").bindingSource("AUTO_SINGLE")
                .boundAt(Instant.now()).build()));
        execution = ExternalGateExecutionEntity.builder().id(gateId).runId(runId)
                .nodeExecutionId(UUID.randomUUID()).nodeId("gate").bindingId(bindingId)
                .adapterId("jenkins@a").providerType("jenkins")
                .completionMode(ExternalGateCompletionMode.CALLBACK)
                .status(ExternalGateExecutionStatus.WAITING)
                .deadlineAt(Instant.now().plusSeconds(600)).startedAt(Instant.now()).build();
        when(executions.findById(gateId)).thenReturn(Optional.of(execution));
        when(executions.findByIdForUpdate(gateId)).thenReturn(Optional.of(execution));
        when(adapters.findById("jenkins@a")).thenReturn(Optional.of(adapter(projectId,
                ExternalAdapterStatus.ACTIVE, new ExternalGateCallbackTokenService().hash(token))));
        when(tx.appendExchange(any())).thenReturn(ExternalGateExchangeEntity.builder()
                .id(UUID.randomUUID()).executionId(gateId).duplicateCount(0).build());
        callbacks = mock(ExternalGateCallbackRepository.class);
        exchanges = mock(ExternalGateExchangeRepository.class);
        when(callbacks.findByExecutionIdAndDedupeKey(any(), any())).thenReturn(Optional.empty());
        service = new ExternalGateCallbackService(executions, bindings,
                new ExternalGateProviderRegistry(List.of(provider)), tx, resolutions,
                new ExternalGateProperties(), runs, callbacks, exchanges, new ObjectMapper(), adapters, mock(org.springframework.transaction.PlatformTransactionManager.class));
    }

    private ExternalAdapterConfigEntity adapter(UUID owner, ExternalAdapterStatus status, String hash) {
        return ExternalAdapterConfigEntity.builder().id("jenkins@a").projectId(owner)
                .providerType("jenkins").status(status).callbackTokenHash(hash).build();
    }

    private String body() { return "{\"gate_id\":\"" + gateId + "\",\"result\":\"SUCCESS\"}"; }
    private String header() { return "Bearer " + token; }

    private void rejectedWith(int status, Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(ExternalGateCallbackService.CallbackRejectedException.class)
                .satisfies(ex -> assertThat(((ExternalGateCallbackService.CallbackRejectedException) ex).status())
                        .isEqualTo(status));
        verify(resolutions, never()).resolveTerminal(any(), any(), any(), any());
    }

    @Test
    void providerCallbackAcceptsAdapterTokenAndResolves() {
        when(provider.parseCallback(any(), any(), any())).thenReturn(new ExternalGateProviderPort.CallbackTerminal(
                new ExternalGateProviderPort.TerminalResult(
                        ExternalGateProviderPort.GateOutcome.SUCCESS, "SUCCESS", 1, null)));
        var accepted = service.accept("jenkins", header(), "evt", body());
        assertThat(accepted.result()).isEqualTo(ExternalGateCallbackService.AcceptResult.ACCEPTED);
        verify(resolutions).resolveTerminal(eq(gateId), any(), eq("CALLBACK"), any());
    }

    @Test
    void apiWithNoDurableCallbackStorageRejectsBeforeJournalingOrApplying() {
        when(provider.parseCallback(any(), any(), any())).thenReturn(new ExternalGateProviderPort.CallbackTerminal(
                new ExternalGateProviderPort.TerminalResult(
                        ExternalGateProviderPort.GateOutcome.SUCCESS, "SUCCESS", 1, null)));
        try (var context = new AnnotationConfigApplicationContext()) {
            TestPropertyValues.of("hgsdlc.application.role=api").applyTo(context);
            context.registerBean(ExternalGateCallbackService.class, () -> service);
            context.refresh();
            rejectedWith(503, () -> context.getBean(ExternalGateCallbackService.class)
                    .accept("jenkins", header(), "provider", body()));
            rejectedWith(503, () -> context.getBean(ExternalGateCallbackService.class)
                    .acceptGeneric(runId, gateId, header(), "generic", "success", null, "{\"status\":\"success\"}"));
            verify(tx, never()).appendExchange(any());
        }
    }

    @Test
    void bearerSchemeIsCaseInsensitiveAndAllowsMultipleSpaces() {
        when(provider.parseCallback(any(), any(), any())).thenReturn(new ExternalGateProviderPort.CallbackTerminal(
                new ExternalGateProviderPort.TerminalResult(
                        ExternalGateProviderPort.GateOutcome.SUCCESS, "SUCCESS", 1, null)));
        var accepted = service.accept("jenkins", "bearer  " + token, "evt", body());
        assertThat(accepted.result()).isEqualTo(ExternalGateCallbackService.AcceptResult.ACCEPTED);
    }

    @Test
    void genericCallbackAcceptsAdapterTokenAndRecordsResult() {
        var accepted = service.acceptGeneric(runId, gateId, header(), "evt", "success",
                java.util.Map.of("tests", 5), "{\"status\":\"success\"}");
        assertThat(accepted.result()).isEqualTo(ExternalGateCallbackService.AcceptResult.ACCEPTED);
        verify(resolutions).resolveTerminal(eq(gateId), any(), eq("CALLBACK"), any());
    }

    @Test
    void missingWrongAndApiKeyTokensHaveSameUnauthorizedResponse() {
        rejectedWith(401, () -> service.accept("jenkins", null, "evt", body()));
        rejectedWith(401, () -> service.accept("jenkins", "Bearer hgdcb_wrong", "evt", body()));
        rejectedWith(401, () -> service.accept("jenkins", "Callback " + token, "evt", body()));
        rejectedWith(401, () -> service.accept("jenkins", token, "evt", body()));
        rejectedWith(401, () -> service.accept("jenkins", "ApiKey hgd_abc", "evt", body()));
        verify(tx, never()).appendExchange(any());
    }

    @Test
    void missingAdapterAndMissingHashHaveSameUnauthorizedResponse() {
        when(adapters.findById("jenkins@a")).thenReturn(Optional.empty());
        rejectedWith(401, () -> service.accept("jenkins", header(), "evt", body()));
        when(adapters.findById("jenkins@a")).thenReturn(Optional.of(adapter(projectId,
                ExternalAdapterStatus.ACTIVE, null)));
        rejectedWith(401, () -> service.accept("jenkins", header(), "evt", body()));
    }

    @Test
    void authenticatedTokenCannotCompletePollingOrForeignProject() {
        execution.setCompletionMode(ExternalGateCompletionMode.POLLING);
        rejectedWith(409, () -> service.accept("jenkins", header(), "evt", body()));
        execution.setCompletionMode(ExternalGateCompletionMode.CALLBACK);
        when(adapters.findById("jenkins@a")).thenReturn(Optional.of(adapter(UUID.randomUUID(),
                ExternalAdapterStatus.ACTIVE, new ExternalGateCallbackTokenService().hash(token))));
        rejectedWith(403, () -> service.accept("jenkins", header(), "evt", body()));
    }

    @Test
    void pathMismatchesAreCheckedAfterAuthentication() {
        rejectedWith(404, () -> service.accept("gitlab", header(), "evt", body()));
        rejectedWith(404, () -> service.acceptGeneric(UUID.randomUUID(), gateId, header(), "evt",
                "success", null, "{}"));
    }

    @Test
    void authenticatedDuplicateAfterTerminalRemainsIdempotentOnBothRoutes() {
        execution.setStatus(ExternalGateExecutionStatus.RESOLVED);
        when(callbacks.findByExecutionIdAndDedupeKey(gateId, "evt"))
                .thenReturn(Optional.of(ExternalGateCallbackEntity.builder().id(UUID.randomUUID()).build()));
        when(exchanges.findDuplicate(gateId, ExternalGateExchangeDirection.INBOUND, "evt"))
                .thenReturn(Optional.of(ExternalGateExchangeEntity.builder().id(UUID.randomUUID()).build()));

        assertThat(service.acceptGeneric(runId, gateId, header(), "evt", "success", null,
                "{\"status\":\"success\"}").result())
                .isEqualTo(ExternalGateCallbackService.AcceptResult.DUPLICATE);
        assertThat(service.accept("jenkins", header(), "evt", body()).result())
                .isEqualTo(ExternalGateCallbackService.AcceptResult.DUPLICATE);
        verify(resolutions, never()).resolveTerminal(any(), any(), any(), any());
    }

    @Test
    void newCallbackAfterTerminalIsRejectedAndJournalledAsLate() {
        execution.setStatus(ExternalGateExecutionStatus.RESOLVED);
        rejectedWith(410, () -> service.acceptGeneric(runId, gateId, header(), "new-event",
                "success", null, "{\"status\":\"success\"}"));
        verify(tx).appendExchange(any());
    }

    @Test
    void callbackAfterDeadlineIsRejectedWithoutResolving() {
        execution.setDeadlineAt(Instant.now().minusSeconds(1));
        rejectedWith(410, () -> service.acceptGeneric(runId, gateId, header(), "late",
                "success", null, "{\"status\":\"success\"}"));
        verify(tx).appendExchange(any());
    }

    @Test
    void providerProgressAndGenericUnknownStatusStayNonTerminal() {
        when(provider.parseCallback(any(), any(), any()))
                .thenReturn(new ExternalGateProviderPort.CallbackIgnored("building"));
        assertThat(service.accept("jenkins", header(), "progress", body()).result())
                .isEqualTo(ExternalGateCallbackService.AcceptResult.NON_TERMINAL);
        assertThat(service.acceptGeneric(runId, gateId, header(), "queued", "queued", null,
                "{\"status\":\"queued\"}").result())
                .isEqualTo(ExternalGateCallbackService.AcceptResult.NON_TERMINAL);
        verify(resolutions, never()).resolveTerminal(any(), any(), any(), any());
    }

    @Test
    void genericFailureRoutesToRework() {
        service.acceptGeneric(runId, gateId, header(), "failed", "failure", null,
                "{\"status\":\"failure\"}");
        var terminal = org.mockito.ArgumentCaptor.forClass(ExternalGateProviderPort.TerminalResult.class);
        verify(resolutions).resolveTerminal(eq(gateId), terminal.capture(), eq("CALLBACK"), any());
        assertThat(terminal.getValue().outcome()).isEqualTo(ExternalGateProviderPort.GateOutcome.REWORK);
    }
}
