package ru.hgd.sdlc.externalgate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalGateExecutionRepository;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.externalgate.port.out.SecretStorePort;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateDispatchWorker;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateProviderRegistry;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateResolutionService;
import ru.hgd.sdlc.application.externalgate.service.ExternalGateTxService;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionStatus;
import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;

import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.inOrder;

/**
 * Dispatch worker: сбой подготовки (секрет/конфиг) обязан завершаться technical
 * failure, а не молчаливой петлёй повторных claim-ов до deadline.
 */
class ExternalGateDispatchWorkerTest {

    private ExternalGateExecutionRepository executionRepository;
    private RunExternalGateBindingRepository bindingRepository;
    private ExternalAdapterConfigRepository adapterConfigRepository;
    private SecretStorePort secretStore;
    private ExternalHttpTransportPort transport;
    private ExternalGateTxService txService;
    private ExternalGateResolutionService resolutionService;
    private ExternalGateDispatchWorker worker;
    private ExecutionRunRepository runRepository;
    private final UUID runId = UUID.randomUUID();
    private ExternalGateProviderPort provider;
    private ru.hgd.sdlc.application.externalgate.service.ExternalGateRequestParameterService requestParameters;

    private final UUID executionId = UUID.randomUUID();
    private final UUID bindingId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        executionRepository = mock(ExternalGateExecutionRepository.class);
        bindingRepository = mock(RunExternalGateBindingRepository.class);
        adapterConfigRepository = mock(ExternalAdapterConfigRepository.class);
        secretStore = mock(SecretStorePort.class);
        when(adapterConfigRepository.lockById(anyString())).thenAnswer(call -> adapterConfigRepository.findById(call.getArgument(0)));
        transport = mock(ExternalHttpTransportPort.class);
        txService = mock(ExternalGateTxService.class);
        resolutionService = mock(ExternalGateResolutionService.class);
        provider = mock(ExternalGateProviderPort.class);
        requestParameters = mock(ru.hgd.sdlc.application.externalgate.service.ExternalGateRequestParameterService.class);
        when(provider.type()).thenReturn("jenkins");
        runRepository = mock(ExecutionRunRepository.class);

        ExternalGateExecutionEntity execution = ExternalGateExecutionEntity.builder()
                .id(executionId).runId(runId)
                .nodeExecutionId(UUID.randomUUID()).nodeId("g")
                .bindingId(bindingId).adapterId("jenkins@t").providerType("jenkins")
                .completionMode(ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode.POLLING)
                .status(ExternalGateExecutionStatus.DISPATCH_PENDING)
                .deadlineAt(Instant.now().plusSeconds(300))
                .startedAt(Instant.now())
                .build();
        when(executionRepository.findClaimableDispatch(any())).thenReturn(List.of(execution));
        RunEntity run = new RunEntity();
        run.setId(execution.getRunId());
        run.setStatus(ru.hgd.sdlc.domain.execution.RunStatus.WAITING_EXTERNAL_GATE);
        when(runRepository.findById(execution.getRunId())).thenReturn(Optional.of(run));
        when(bindingRepository.findById(bindingId)).thenReturn(Optional.of(
                RunExternalGateBindingEntity.builder()
                        .id(bindingId).runId(execution.getRunId()).nodeId("g").adapterId("jenkins@t")
                        .configYaml("connection: {}").configSha256("x")
                        .bindingSource("AUTO_SINGLE").boundAt(Instant.now()).build()));
        ExternalAdapterConfigEntity adapter = ExternalAdapterConfigEntity.builder()
                .id("jenkins@t").providerType("jenkins").displayName("t")
                .configYaml("connection: {}").configSha256("x").secretRef("encdb://1")
                .createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(adapterConfigRepository.findById("jenkins@t")).thenReturn(Optional.of(adapter));

        worker = new ExternalGateDispatchWorker(
                executionRepository,
                bindingRepository,
                new ru.hgd.sdlc.application.externalgate.service.ExternalAdapterRuntimeAccess(adapterConfigRepository, secretStore),
                new ExternalGateProviderRegistry(List.of(provider)),
                transport,
                txService,
                resolutionService,
                runRepository,
                new ExternalGateProperties(),
                requestParameters);
    }

    @Test
    void unresolvedParameterFailsBeforeDispatchAndDoesNotRetry() {
        when(secretStore.resolve("encdb://1")).thenReturn("token".getBytes(StandardCharsets.UTF_8));
        when(provider.parseAndValidate(anyString())).thenReturn(mock(ExternalGateProviderPort.ProviderConfig.class));
        when(requestParameters.resolve(any(), any(), any(), any())).thenThrow(
                new ru.hgd.sdlc.application.externalgate.model.RequestParameterException("TEMPLATE_VAR_UNRESOLVED", "body parameter CUSTOM"));
        worker.dispatchPending();
        verify(resolutionService).technicalFailure(eq(executionId), eq("TEMPLATE_VAR_UNRESOLVED"), anyString());
        verify(transport, never()).execute(any(), any());
        verify(txService, never()).beginDispatch(any());
        verify(txService, never()).scheduleDispatchRetry(any(), any());
    }

    @Test
    void unavailableSecretFailsGateInsteadOfSilentRetryLoop() {
        when(secretStore.resolve("encdb://1")).thenThrow(new IllegalStateException("Secret not found"));

        worker.dispatchPending();

        verify(resolutionService).technicalFailure(eq(executionId), eq("SECRET_UNAVAILABLE"), anyString());
        verify(txService, never()).triggerAccepted(any(), any(), any());
        verify(transport, never()).execute(any(), any());
    }

    @Test
    void startupRecoversUncertainDispatchBeforeClaimingNewWork() {
        ExternalGateExecutionEntity interrupted = ExternalGateExecutionEntity.builder()
                .id(UUID.randomUUID()).status(ExternalGateExecutionStatus.DISPATCHING).build();
        when(executionRepository.findByStatusIn(List.of(ExternalGateExecutionStatus.DISPATCHING)))
                .thenReturn(List.of(interrupted));
        when(executionRepository.findClaimableDispatch(any())).thenReturn(List.of());

        worker.dispatchPending();

        var order = inOrder(txService, executionRepository);
        order.verify(txService).recoverDispatchAfterRestart(interrupted.getId());
        order.verify(executionRepository).findClaimableDispatch(any());
        verify(transport, never()).execute(any(), any());
    }

    @Test
    void providerErrorAfterPostDoesNotAutomaticallyStartAnotherJob() {
        when(secretStore.resolve("encdb://1")).thenReturn("secret".getBytes(StandardCharsets.UTF_8));
        var config = mock(ExternalGateProviderPort.ProviderConfig.class);
        when(provider.parseAndValidate(anyString())).thenReturn(config);
        when(provider.buildTriggerRequest(eq(config), anyString(), any())).thenReturn(
                new ExternalGateProviderPort.ExternalGateHttpRequest("POST", "https://ci/trigger",
                        java.util.Map.of(), null));
        when(provider.buildCrumbRequest(eq(config), anyString())).thenReturn(Optional.empty());
        when(txService.beginDispatch(executionId)).thenReturn(true);
        when(transport.execute(any(), any())).thenReturn(
                new ExternalGateProviderPort.ExternalGateHttpResponse(503, java.util.Map.of(), "unavailable"));
        when(provider.parseTriggerResponse(eq(config), any())).thenReturn(
                ExternalGateProviderPort.TriggerOutcome.error("PROVIDER_UNAVAILABLE", "HTTP 503"));

        worker.dispatchPending();

        verify(txService).markDeliveryUnknown(executionId, "HTTP 503");
        verify(txService, never()).scheduleDispatchRetry(any(), any());
    }

    @Test
    void triggerThatNeverLeftTheBackendIsJournaledAsAFailedIntegrationCall() {
        when(secretStore.resolve("encdb://1")).thenReturn("secret".getBytes(StandardCharsets.UTF_8));
        var config = mock(ExternalGateProviderPort.ProviderConfig.class);
        when(provider.parseAndValidate(anyString())).thenReturn(config);
        when(provider.buildTriggerRequest(eq(config), anyString(), any())).thenReturn(
                new ExternalGateProviderPort.ExternalGateHttpRequest("POST", "https://ci/trigger",
                        java.util.Map.of(), null));
        when(provider.buildCrumbRequest(eq(config), anyString())).thenReturn(Optional.empty());
        when(txService.beginDispatch(executionId)).thenReturn(true);
        when(transport.execute(any(), any())).thenThrow(new ExternalHttpTransportPort.ExternalGateTransportException(
                "Connection refused", false, null));
        ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder integrationCalls =
                mock(ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder.class);
        org.springframework.test.util.ReflectionTestUtils.setField(worker, "integrationCalls", integrationCalls);

        worker.dispatchPending();

        verify(txService).scheduleDispatchRetry(eq(executionId), any());
        verify(integrationCalls).call(eq("external_gate"), eq("jenkins@t"), any(), isNull(), eq(false),
                eq("transport_error"), eq("Connection refused"));
    }

    @Test
    void acceptedTriggerIsJournaledWithTheProjectOfTheRun() {
        UUID projectId = UUID.randomUUID();
        RunEntity run = new RunEntity();
        run.setId(runId);
        run.setProjectId(projectId);
        run.setStatus(ru.hgd.sdlc.domain.execution.RunStatus.WAITING_EXTERNAL_GATE);
        when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        when(secretStore.resolve("encdb://1")).thenReturn("secret".getBytes(StandardCharsets.UTF_8));
        var config = mock(ExternalGateProviderPort.ProviderConfig.class);
        when(provider.parseAndValidate(anyString())).thenReturn(config);
        when(provider.buildTriggerRequest(eq(config), anyString(), any())).thenReturn(
                new ExternalGateProviderPort.ExternalGateHttpRequest("POST", "https://ci/trigger",
                        java.util.Map.of(), null));
        when(provider.buildCrumbRequest(eq(config), anyString())).thenReturn(Optional.empty());
        when(txService.beginDispatch(executionId)).thenReturn(true);
        when(transport.execute(any(), any())).thenReturn(
                new ExternalGateProviderPort.ExternalGateHttpResponse(201, java.util.Map.of(), "queued"));
        when(provider.parseTriggerResponse(eq(config), any())).thenReturn(
                new ExternalGateProviderPort.TriggerOutcome(true, "job-7", null, null));
        ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder integrationCalls =
                mock(ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder.class);
        org.springframework.test.util.ReflectionTestUtils.setField(worker, "integrationCalls", integrationCalls);

        worker.dispatchPending();

        verify(integrationCalls).call(eq("external_gate"), eq("jenkins@t"), eq(runId), eq(projectId), eq(true),
                eq("http_201"), isNull());
    }
}
