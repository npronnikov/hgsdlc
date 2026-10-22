package ru.hgd.sdlc.externalgate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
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
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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

    private final UUID executionId = UUID.randomUUID();
    private final UUID bindingId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        executionRepository = mock(ExternalGateExecutionRepository.class);
        bindingRepository = mock(RunExternalGateBindingRepository.class);
        adapterConfigRepository = mock(ExternalAdapterConfigRepository.class);
        secretStore = mock(SecretStorePort.class);
        transport = mock(ExternalHttpTransportPort.class);
        txService = mock(ExternalGateTxService.class);
        resolutionService = mock(ExternalGateResolutionService.class);
        var provider = mock(ExternalGateProviderPort.class);
        when(provider.type()).thenReturn("jenkins");
        var runRepository = mock(ExecutionRunRepository.class);
        var runRepoRepository = mock(RunRepositoryRepository.class);

        ExternalGateExecutionEntity execution = ExternalGateExecutionEntity.builder()
                .id(executionId).runId(UUID.randomUUID())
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
        lenient().when(runRepoRepository.findByRunIdOrderBySelectionOrderAscAliasAsc(any()))
                .thenReturn(List.of());
        when(bindingRepository.findById(bindingId)).thenReturn(Optional.of(
                RunExternalGateBindingEntity.builder()
                        .id(bindingId).runId(execution.getRunId()).nodeId("g").adapterId("jenkins@t")
                        .configYaml("connection: {}").configSha256("x")
                        .bindingSource("AUTO_SINGLE").boundAt(Instant.now()).build()));
        ExternalAdapterConfigEntity adapter = ExternalAdapterConfigEntity.builder()
                .id("jenkins@t").providerType("jenkins").displayName("t")
                .configYaml("connection: {}").configSha256("x").secretRef("mem://1")
                .createdAt(Instant.now()).updatedAt(Instant.now()).build();
        when(adapterConfigRepository.findById("jenkins@t")).thenReturn(Optional.of(adapter));

        worker = new ExternalGateDispatchWorker(
                executionRepository,
                bindingRepository,
                adapterConfigRepository,
                secretStore,
                new ExternalGateProviderRegistry(List.of(provider)),
                transport,
                txService,
                resolutionService,
                runRepository,
                runRepoRepository,
                new ExternalGateProperties());
    }

    @Test
    void unavailableSecretFailsGateInsteadOfSilentRetryLoop() {
        when(secretStore.resolve("mem://1")).thenThrow(new IllegalStateException("in-memory secret lost"));

        worker.dispatchPending();

        verify(resolutionService).technicalFailure(eq(executionId), eq("SECRET_UNAVAILABLE"), anyString());
        verify(txService, never()).triggerAccepted(any(), any(), any());
        verify(transport, never()).execute(any(), any());
    }
}
