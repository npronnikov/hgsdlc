package ru.hgd.sdlc.application.externalgate.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ExternalGateHttpRequest;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ExternalGateHttpResponse;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ProtocolException;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ProviderConfig;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ProviderExecutionState;
import ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;
import ru.hgd.sdlc.domain.externalgate.ExternalGateExecutionEntity;
import ru.hgd.sdlc.domain.externalgate.RunExternalGateBindingEntity;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

class OwnedExternalGateWorkerTest {
    private final RunWork work = new RunWork(UUID.randomUUID(), "worker", UUID.randomUUID(), 1, "gate", UUID.randomUUID());
    private final OwnedExternalGateWork gates = mock(OwnedExternalGateWork.class);
    private final ExternalGateProviderPort provider = mock(ExternalGateProviderPort.class);
    private final ExternalHttpTransportPort transport = mock(ExternalHttpTransportPort.class);
    private final ProviderConfig config = mock(ProviderConfig.class);
    private final ExternalGateProperties properties = new ExternalGateProperties();
    private final ExternalGateExecutionEntity gate = ExternalGateExecutionEntity.builder()
            .providerType("jenkins").adapterId("jenkins@fixture").bindingId(UUID.randomUUID())
            .completionMode(ExternalGateCompletionMode.POLLING).externalPhase("QUEUE").build();
    private final OwnedExternalGateWork.Candidate candidate = new OwnedExternalGateWork.Candidate(
            RunEntity.builder().id(work.runId()).build(), gate, OwnedExternalGateWork.Action.POLL);
    private OwnedExternalGateWorker worker;

    @BeforeEach
    void setUp() {
        var bindings = mock(RunExternalGateBindingRepository.class);
        var access = mock(ExternalAdapterRuntimeAccess.class);
        var providers = mock(ExternalGateProviderRegistry.class);
        worker = new OwnedExternalGateWorker(gates, mock(OwnedExternalGateCallbackResolver.class), bindings, access,
                providers, transport, mock(ExternalGateRequestParameterService.class), properties);
        when(gates.findDue(work)).thenReturn(Optional.of(candidate));
        when(gates.isDue(work, candidate)).thenReturn(true);
        when(bindings.findById(gate.getBindingId())).thenReturn(Optional.of(
                RunExternalGateBindingEntity.builder().configYaml("fixture").build()));
        when(providers.require(gate.getProviderType())).thenReturn(provider);
        when(provider.parseAndValidate("fixture")).thenReturn(config);
        when(access.read(gate.getAdapterId(), gate.getCompletionMode())).thenReturn(
                new ExternalAdapterRuntimeAccess.Access(ExternalAdapterConfigEntity.builder().build(), "fixture"));
    }

    @ParameterizedTest
    @CsvSource({"303, UNKNOWN, DELIVERY_UNKNOWN", "307, REJECTED, JOB_NOT_FOUND", "0, REJECTED, JOB_NOT_FOUND"})
    void onlyPost404ConfirmsTriggerRejection(int redirect, OwnedExternalGateWork.Delivery delivery, String code) {
        var trigger = new OwnedExternalGateWork.Candidate(candidate.run(), gate, OwnedExternalGateWork.Action.TRIGGER);
        var claim = new OwnedExternalGateWork.TriggerClaim(gate.getId(), UUID.randomUUID(), 1);
        var request = new ExternalGateHttpRequest("POST", "https://ci.example.test/trigger", Map.of(), "");
        var response = new ExternalGateHttpResponse(404, Map.of(), null, redirect == 0 ? null : "/next", redirect == 303);
        when(gates.findDue(work)).thenReturn(Optional.of(trigger));
        when(provider.buildTriggerRequest(eq(config), eq("fixture"), any())).thenReturn(request);
        when(gates.claimTrigger(work, trigger, request)).thenReturn(Optional.of(claim));
        when(gates.canDeliver(work, claim)).thenReturn(true);
        when(transport.execute(request, properties.getHttpTimeout())).thenReturn(response);
        when(provider.parseTriggerResponse(config, response))
                .thenReturn(ExternalGateProviderPort.TriggerOutcome.error("JOB_NOT_FOUND", "Job not found"));

        worker.process(work);

        verify(gates).finishTrigger(eq(work), eq(claim), argThat(observed -> observed.delivery() == delivery
                && observed.response() == response && code.equals(observed.code())));
        verify(transport).execute(request, properties.getHttpTimeout());
    }

    @Test
    void invalidSavedLocatorRecordsErrorWithoutSendingOrRescheduling() {
        gate.setExternalLocator("/login?from=/queue/item/7/");
        var state = new ProviderExecutionState(gate.getExternalPhase(), gate.getExternalLocator());
        when(provider.buildPollRequest(config, state, "fixture"))
                .thenThrow(new ProtocolException("INVALID_RESPONSE", "Invalid queue locator", false));

        worker.poll(work);

        verifyNoInteractions(transport);
        verify(gates).findDue(work);
        verify(gates).isDue(work, candidate);
        verify(gates).savePollError(work, candidate, "INVALID_RESPONSE", "Invalid queue locator", null, null);
        verifyNoMoreInteractions(gates);
    }

    @Test
    void missingQueueItemAfterHttp404StillReschedulesPoll() {
        gate.setExternalLocator("https://ci.example.test/queue/item/7/");
        var state = new ProviderExecutionState(gate.getExternalPhase(), gate.getExternalLocator());
        var request = new ExternalGateHttpRequest("GET", gate.getExternalLocator() + "api/json", Map.of(), null);
        var response = new ExternalGateHttpResponse(404, Map.of(), null);
        when(provider.buildPollRequest(config, state, "fixture")).thenReturn(request);
        when(transport.execute(request, properties.getHttpTimeout())).thenReturn(response);
        when(provider.parsePollResponse(config, response))
                .thenThrow(new ProtocolException("LOCATOR_LOST", "Queue item disappeared", false));

        worker.poll(work);

        verify(gates).findDue(work);
        verify(gates).isDue(work, candidate);
        verify(gates).reschedulePoll(work, candidate, null, ExternalGateProperties.POLL_INTERVAL.multipliedBy(2),
                request, response, "LOCATOR_LOST");
        verifyNoMoreInteractions(gates);
    }
}
